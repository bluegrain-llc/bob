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
        if (!Arrays.asList("ROOT","PACKAGE","CATALOG","TRIAL","DEFINITIONS").contains(role)) throw new IllegalArgumentException("Signing role");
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
            Map<String,Object> roles=Json.map(document.get("roles"));
            Set<String> mandatory=Set.of("ROOT","PACKAGE","CATALOG");
            if (!roles.keySet().containsAll(mandatory) || !Set.of("ROOT","PACKAGE","CATALOG","TRIAL","DEFINITIONS").containsAll(roles.keySet()))
                throw new IllegalArgumentException("Root signing roles");
            Set<Object> assigned=new HashSet<>();
            for(String role:roles.keySet()) {
                Map<String,Object> policy=Json.map(roles.get(role)); Json.fields(policy,"keys","threshold");
                List<Object> ids=Json.array(policy.get("keys")); long threshold=Json.integer(policy.get("threshold"));
                if (ids.isEmpty() || new HashSet<>(ids).size()!=ids.size() || threshold<1 || threshold>ids.size()) throw new IllegalArgumentException("Role threshold");
                for(Object id:ids) {
                    if (!keys.containsKey(Json.string(id))) throw new IllegalArgumentException("Unknown role key");
                    if (!assigned.add(id)) throw new IllegalArgumentException("Signing roles must be separate");
                }
                if (role.equals("ROOT") && (ids.size()!=3 || threshold!=2)) throw new IllegalArgumentException("Root needs 2 of 3 offline keys");
            }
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
            Object allowed=Json.map(document.get("roles")).get(role);
            if (allowed==null) throw new IllegalArgumentException("Unprovisioned signing role");
            Map<String,Object> policy=Json.map(allowed);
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
    /** One case and reporting installation, exact baseline and replacement bytes. */
    public static Map<String,Object> trial(Root root,byte[] envelope,String owner,String installation,
            String caseId,String adapter,String evidence,long now) {
        root.fresh(now);
        Map<String,Object> trial=Json.map(Json.parse(root.verify(envelope,"TRIAL",PACKAGE_LIMIT),PACKAGE_LIMIT));
        Json.fields(trial,"schema","kind","owner_sha256","installation_id","case_id","adapter_sha256","evidence_sha256",
                "baseline_sha256","candidate_sha256","candidate","issued_at","expires","protocol","ecu","request");
        if (Json.integer(trial.get("schema"))!=1 || !owner.equals(trial.get("owner_sha256"))
                || !installation.equals(trial.get("installation_id")) || !caseId.equals(trial.get("case_id"))
                || !adapter.equals(trial.get("adapter_sha256")) || !evidence.equals(trial.get("evidence_sha256")))
            throw new IllegalArgumentException("Wrong investigation target");
        long issued=Instant.parse(Json.string(trial.get("issued_at"))).getEpochSecond();
        long expires=Instant.parse(Json.string(trial.get("expires"))).getEpochSecond();
        if (issued>now || expires<=now || expires<=issued || expires-issued>7*86400L)
            throw new IllegalArgumentException("Trial authorization expired or outside its validity period");
        for (String field:List.of("owner_sha256","adapter_sha256","evidence_sha256","baseline_sha256","candidate_sha256"))
            if (!Json.string(trial.get(field)).matches("[a-f0-9]{64}")) throw new IllegalArgumentException("Trial digest");
        String baseline=Json.string(trial.get("baseline_sha256"));
        String candidate=Json.string(trial.get("candidate_sha256"));
        if (baseline.equals(candidate) || !sha(base64(trial.get("candidate"))).equals(candidate)
                || root.denied(candidate) || root.denied(baseline) || root.denied(sha(envelope)))
            throw new IllegalArgumentException("Unauthorized trial package");
        if ("bridge".equals(trial.get("kind"))) {
            if (trial.get("protocol")!=null || trial.get("ecu")!=null || trial.get("request")!=null)
                throw new IllegalArgumentException("Bridge trial scope");
        } else if ("definitions".equals(trial.get("kind"))) {
            long protocol=Json.integer(trial.get("protocol"));
            String ecu=Json.string(trial.get("ecu"));
            if (protocol<1 || protocol>9 || !ecu.matches("[0-9A-F]{"+(protocol<6?6:(protocol==6||protocol==8?3:8))+"}")
                    || !Json.string(trial.get("request")).matches("01[0-9A-F]{2}"))
                throw new IllegalArgumentException("Definition trial scope");
        } else throw new IllegalArgumentException("Trial kind");
        return trial;
    }
    /** A reviewed scalar definition never introduces an executable expression or a service. */
    public static Map<String,Object> definition(Root root,byte[] envelope,String request,long now) {
        root.fresh(now);
        byte[] bytes=root.verify(envelope,"DEFINITIONS",ROOT_LIMIT);
        if (root.denied(sha(bytes)) || root.denied(sha(envelope))) throw new IllegalArgumentException("Definition denied");
        Map<String,Object> definition=Json.map(Json.parse(bytes,ROOT_LIMIT));
        Json.fields(definition,"schema","version","request","width","multiplier","divisor","offset","unit","source_sha256");
        if (Json.integer(definition.get("schema"))!=1 || Json.integer(definition.get("version"))<1
                || !request.equals(definition.get("request")) || !request.matches("01[0-9A-F]{2}")
                || !Json.string(definition.get("source_sha256")).matches("[a-f0-9]{64}")
                || !Json.string(definition.get("unit")).matches("[a-zA-Z0-9%°/ _-]{1,32}"))
            throw new IllegalArgumentException("Metric definition");
        long width=Json.integer(definition.get("width"));
        double multiplier=scalar(definition.get("multiplier")), divisor=scalar(definition.get("divisor")),
               offset=scalar(definition.get("offset"));
        if (width<1 || width>4 || divisor==0 || !Double.isFinite((Math.pow(256,width)-1)*multiplier/divisor+offset))
            throw new IllegalArgumentException("Metric arithmetic bounds");
        return definition;
    }
    private static double scalar(Object value) {
        if (!(value instanceof Number) || !Double.isFinite(((Number)value).doubleValue()))
            throw new IllegalArgumentException("Invalid scalar");
        return ((Number)value).doubleValue();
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
