package com.bluegrain.obdscript;

import java.nio.charset.StandardCharsets;
import java.security.*;
import java.security.interfaces.RSAKey;
import java.security.spec.X509EncodedKeySpec;
import java.time.Instant;
import java.util.*;

/** Exact-byte, domain-separated RSA envelopes. Root bytes originate in the app. */
public final class Trust {
    public static final int PACKAGE_LIMIT=1024*1024, ROOT_LIMIT=65536, CATALOG_LIMIT=262144;
    public static String sha(byte[] bytes) {
        try { StringBuilder out=new StringBuilder(); for(byte b:MessageDigest.getInstance("SHA-256").digest(bytes)) out.append(String.format(Locale.ROOT,"%02x",b&255)); return out.toString(); }
        catch (GeneralSecurityException e) { throw new IllegalStateException(e); }
    }
    public static byte[] base64(Object value) {
        String text=Json.string(value);
        if (text.length()%4!=0) throw new IllegalArgumentException("Invalid base64 length");
        int padding=text.endsWith("==") ? 2 : text.endsWith("=") ? 1 : 0;
        for(int i=0;i<text.length()-padding;i++) {
            char c=text.charAt(i);
            if (!(c>='A'&&c<='Z') && !(c>='a'&&c<='z') && !(c>='0'&&c<='9') && c!='+' && c!='/') throw new IllegalArgumentException("Invalid base64");
        }
        byte[] bytes=Base64.getDecoder().decode(text);
        if (!Base64.getEncoder().encodeToString(bytes).equals(text)) throw new IllegalArgumentException("Noncanonical base64"); return bytes;
    }
    public static byte[] payload(byte[] envelope,int limit) {
        Map<String,Object> outer=Json.map(Json.parse(envelope,limit)); Json.fields(outer,"payload","signatures");
        return base64(outer.get("payload"));
    }
    public static byte[] signedBytes(String role,byte[] payload) {
        if (!Arrays.asList("ROOT","PACKAGE","CATALOG").contains(role)) throw new IllegalArgumentException("Signing role");
        byte[] prefix=("GarageAid/OBD-SCRIPT/"+role+"/v1\0").getBytes(StandardCharsets.US_ASCII);
        byte[] out=Arrays.copyOf(prefix,prefix.length+payload.length); System.arraycopy(payload,0,out,prefix.length,payload.length); return out;
    }
    public static final class Root {
        public final Map<String,Object> document;
        public final long version;
        private final Map<String,PublicKey> keys=new HashMap<>();
        public Root(byte[] envelope) {
            document=Json.map(Json.parse(payload(envelope,ROOT_LIMIT),ROOT_LIMIT));
            Json.fields(document,"schema","version","expires","keys","roles","denied_digests","retained_digests");
            if (Json.integer(document.get("schema"))!=1 || (version=Json.integer(document.get("version")))<1) throw new IllegalArgumentException("Root version");
            Map<String,Object> encoded=Json.map(document.get("keys")); if(encoded.size()>16) throw new IllegalArgumentException("Root key limit");
            try {
                for(Map.Entry<String,Object> item:encoded.entrySet()) {
                    byte[] der=base64(item.getValue()); PublicKey key=KeyFactory.getInstance("RSA").generatePublic(new X509EncodedKeySpec(der));
                    if (!sha(der).equals(item.getKey()) || ((RSAKey)key).getModulus().bitLength()!=3072) throw new IllegalArgumentException("Root key"); keys.put(item.getKey(),key);
                }
            } catch (GeneralSecurityException e) { throw new IllegalArgumentException("Root key",e); }
            Map<String,Object> roles=Json.map(document.get("roles")); Json.fields(roles,"ROOT","PACKAGE","CATALOG");
            for(String role:roles.keySet()) {
                Map<String,Object> policy=Json.map(roles.get(role)); Json.fields(policy,"keys","threshold");
                List<Object> ids=Json.array(policy.get("keys")); long threshold=Json.integer(policy.get("threshold"));
                if (ids.isEmpty() || new HashSet<>(ids).size()!=ids.size() || threshold<1 || threshold>ids.size()) throw new IllegalArgumentException("Role threshold");
                for(Object id:ids) if (!keys.containsKey(Json.string(id))) throw new IllegalArgumentException("Unknown role key");
                if (role.equals("ROOT") && (ids.size()!=3 || threshold!=2)) throw new IllegalArgumentException("Root needs 2 of 3 offline keys");
            }
            Set<Object> rootKeys=new HashSet<>(Json.array(Json.map(roles.get("ROOT")).get("keys")));
            Set<Object> packageKeys=new HashSet<>(Json.array(Json.map(roles.get("PACKAGE")).get("keys")));
            Set<Object> catalogKeys=new HashSet<>(Json.array(Json.map(roles.get("CATALOG")).get("keys")));
            if (!Collections.disjoint(rootKeys,packageKeys) || !Collections.disjoint(rootKeys,catalogKeys) || !Collections.disjoint(packageKeys,catalogKeys)) throw new IllegalArgumentException("Signing roles must be separate");
            digests(document.get("denied_digests")); digests(document.get("retained_digests"));
            verify(envelope,"ROOT",ROOT_LIMIT);
        }
        public Root next(byte[] envelope) {
            verify(envelope,"ROOT",ROOT_LIMIT); Root next=new Root(envelope);
            if (next.version!=version+1) throw new IllegalArgumentException("Nonsequential root"); return next;
        }
        public void fresh(long now) { if (Instant.parse(Json.string(document.get("expires"))).getEpochSecond()<=now) throw new IllegalArgumentException("Expired root"); }
        public boolean denied(String digest) { return Json.array(document.get("denied_digests")).contains(digest); }
        public byte[] verify(byte[] envelope,String role,int limit) {
            Map<String,Object> outer=Json.map(Json.parse(envelope,limit)); Json.fields(outer,"payload","signatures");
            byte[] data=base64(outer.get("payload")); List<Object> signatures=Json.array(outer.get("signatures"));
            if (signatures.isEmpty() || signatures.size()>8) throw new IllegalArgumentException("Signature count");
            Map<String,Object> policy=Json.map(Json.map(document.get("roles")).get(role));
            List<Object> permitted=Json.array(policy.get("keys")); Set<String> seen=new HashSet<>(); int valid=0;
            for(Object row:signatures) {
                Map<String,Object> item=Json.map(row); Json.fields(item,"key_id","signature"); String id=Json.string(item.get("key_id"));
                if (!seen.add(id)) throw new IllegalArgumentException("Duplicate signer"); byte[] signature=base64(item.get("signature"));
                if (signature.length!=384) throw new IllegalArgumentException("Signature length");
                if (!permitted.contains(id)) continue;
                try { Signature verifier=Signature.getInstance("SHA256withRSA"); verifier.initVerify(keys.get(id)); verifier.update(signedBytes(role,data)); if(verifier.verify(signature)) valid++; }
                catch (GeneralSecurityException error) { throw new IllegalArgumentException("Signature verification",error); }
            }
            if (valid<Json.integer(policy.get("threshold"))) {
                if (role.equals("PACKAGE") && Json.array(document.get("retained_digests")).contains(sha(envelope))) return data;
                throw new IllegalArgumentException("Signature threshold");
            }
            return data;
        }
    }
    public static void digests(Object value) {
        List<Object> list=Json.array(value); if (list.size()>128 || new HashSet<>(list).size()!=list.size()) throw new IllegalArgumentException("Digest list");
        for(Object digest:list) if (!Json.string(digest).matches("[a-f0-9]{64}")) throw new IllegalArgumentException("Digest");
    }
    public static Map<String,Object> catalog(Root root,byte[] envelope,String channel,long minimum,long now) {
        root.fresh(now); Map<String,Object> catalog=Json.map(Json.parse(root.verify(envelope,"CATALOG",CATALOG_LIMIT),CATALOG_LIMIT));
        Json.fields(catalog,"schema","channel","bridge_major","sequence","issued_at","expires","operation_id","entries","withdrawals");
        long issued=Instant.parse(Json.string(catalog.get("issued_at"))).getEpochSecond(), expires=Instant.parse(Json.string(catalog.get("expires"))).getEpochSecond();
        if (Json.integer(catalog.get("schema"))!=1 || Json.integer(catalog.get("bridge_major"))!=1 || !channel.equals(catalog.get("channel"))
            || Json.integer(catalog.get("sequence"))<minimum || issued>now+300 || expires<=now || expires<=issued || expires-issued>86400) throw new IllegalArgumentException("Catalog freshness/version");
        if (Json.array(catalog.get("entries")).size()>128 || Json.array(catalog.get("withdrawals")).size()>128) throw new IllegalArgumentException("Catalog limits");
        if (!Json.string(catalog.get("operation_id")).matches("[A-Za-z0-9_-]{1,128}")) throw new IllegalArgumentException("Operation ID");
        Set<String> ids=new HashSet<>(), denied=new HashSet<>();
        for(Object value:Json.array(catalog.get("entries"))) {
            Map<String,Object> entry=Json.map(value);
            Json.fields(entry,"id","version","sha256","length","release_sequence","basis_points","rollout_salt","baseline_sha256","baseline_length","baseline_version");
            if (!ids.add(Json.string(entry.get("id"))) || !Json.string(entry.get("id")).matches("[a-z0-9-]{1,64}")) throw new IllegalArgumentException("Duplicate/invalid package ID");
            for(String field:Arrays.asList("sha256","baseline_sha256")) if (!Json.string(entry.get(field)).matches("[a-f0-9]{64}")) throw new IllegalArgumentException("Catalog digest");
            for(String field:Arrays.asList("length","baseline_length")) if (Json.integer(entry.get(field))<1 || Json.integer(entry.get(field))>PACKAGE_LIMIT) throw new IllegalArgumentException("Object length");
            for(String field:Arrays.asList("version","baseline_version")) if (!Json.string(entry.get(field)).matches("[0-9]+\\.[0-9]+\\.[0-9]+")) throw new IllegalArgumentException("Package version");
            if (Json.integer(entry.get("basis_points"))<0 || Json.integer(entry.get("basis_points"))>10000 || Json.integer(entry.get("release_sequence"))<1
                || Json.string(entry.get("rollout_salt")).getBytes(StandardCharsets.UTF_8).length>128) throw new IllegalArgumentException("Rollout policy");
        }
        for(Object value:Json.array(catalog.get("withdrawals"))) {
            Map<String,Object> item=Json.map(value); Json.fields(item,"sha256","mode"); String digest=Json.string(item.get("sha256"));
            if (!digest.matches("[a-f0-9]{64}") || !denied.add(digest) || !Arrays.asList("normal","deny").contains(item.get("mode"))) throw new IllegalArgumentException("Withdrawal policy");
        }
        return catalog;
    }
    public static Map<String,Object> packagePayload(byte[] payload,int appVersion,Set<String> capabilities) {
        Map<String,Object> pack=Json.map(Json.parse(payload,PACKAGE_LIMIT));
        Json.fields(pack,"schema","id","version","release_sequence","bridge","result_schema","min_app_version_code","rhino","required_capabilities","supported_transports","entry","modules");
        if (Json.integer(pack.get("schema"))!=1 || !Json.string(pack.get("id")).matches("[a-z0-9]+(?:-[a-z0-9]+)*")
            || Json.string(pack.get("id")).length()>64 || !Json.string(pack.get("version")).matches("[0-9]+\\.[0-9]+\\.[0-9]+")
            || Json.integer(pack.get("release_sequence"))<1 || Json.integer(pack.get("result_schema"))!=1
            || Json.integer(pack.get("min_app_version_code"))<1 || Json.integer(pack.get("min_app_version_code"))>appVersion) throw new IllegalArgumentException("Package compatibility");
        Map<String,Object> bridge=Json.map(pack.get("bridge")); Json.fields(bridge,"major","min_minor");
        if (Json.integer(bridge.get("major"))!=1 || Json.integer(bridge.get("min_minor"))!=0) throw new IllegalArgumentException("Bridge range");
        Map<String,Object> engine=Json.map(pack.get("rhino")); Json.fields(engine,"min","max_exclusive");
        if (!"1.9.2".equals(engine.get("min")) || !"2.0.0".equals(engine.get("max_exclusive"))) throw new IllegalArgumentException("Engine range");
        List<Object> required=Json.array(pack.get("required_capabilities"));
        if (required.isEmpty() || required.size()>32 || new HashSet<>(required).size()!=required.size() || !capabilities.containsAll(required)) throw new IllegalArgumentException("Missing native capability");
        List<Object> transports=Json.array(pack.get("supported_transports"));
        if (transports.isEmpty() || transports.size()>4 || new HashSet<>(transports).size()!=transports.size()
            || !Arrays.asList("classic.spp","ble.gatt","wifi.tcp","usb.serial").containsAll(transports)) throw new IllegalArgumentException("Transport claims");
        return pack;
    }
}
