"""Stdio AI tools for the diagnostic catalog and supplied observations.

python3 -m diagnostics.mcp [--root ARTIFACT_DIRECTORY] [--enable-online]
Online mode explicitly permits queries to NHTSA. No tool connects to a car.
"""
import argparse
import json
from pathlib import Path
import sqlite3
import sys

from . import standard_identity, analysis, applicability, calibration_info, capture_metrics, captures, catalog, chrysler, decode, elm, firmware, fixtures, ford, gm, gm_can_monitors, gm_identity, gm_monitors, gm_parameters, identity, kw1281, legacy_mode06, logger_profiles, mode06, nissan_ecm, plans, readiness, references, ssm, standard_obd, subaru_calibrations, toyota_calibrations, toyota_hybrid, vehicle_info, xgauge
from . import traverse_recipes, montero_recipes, honda_recipes, coverage_cards, elm_parameters, emission_faults, ford_recipes, silverado_recipes, honda_legacy, honda_suite, plan_metrics, standard_core, toyota_recipes, toyota_catalog, toyota_did, toyota_legacy_read, toyota_vehicle, toyota_vin
from . import module_reads, programming

LIMIT = 2 * 1024 * 1024
PROTOCOLS = {"2025-11-25", "2025-06-18", "2025-03-26", "2024-11-05"}
STRING = {"type": "string", "minLength": 1, "maxLength": 256}
NUMBER = {"type": "number"}


def tool(name, description, properties, required=(), online=False):
    return {"name": name, "description": description,
            "inputSchema": {"type": "object", "properties": properties, "required": list(required), "additionalProperties": False},
            "annotations": {"readOnlyHint": True, "destructiveHint": False, "idempotentHint": not online, "openWorldHint": online}}


TOOLS = [
    tool('diagnostic_programming_plan', 'Review an owner-prepared exact Speeduino Mega2560 programming session: image/source hashes, per-page diff, original backup, bench prerequisites, simulator evidence and durable state/consent. No hardware access, authorization, reset, coding, actuator or flash execution. The separate local owner CLI is required for any programming attempt.', {'session_name': {'type': 'string', 'pattern': '^[a-zA-Z0-9_-]{1,64}$', 'maxLength':64}}, ['session_name']),
    tool('diagnostic_module_reads', 'Inspect four named source module cards or interpret an exact reviewed identity, DTC or data reply. No vehicle connection or installed fitment. Preserve route, session, discovery, source, simulator, gateway and hardware limitations. Cards requires other fields null; decode requires all selectors and explicit discovery replies.', {
        'operation': {'type': 'string', 'enum': ['cards', 'decode']},
        'recipe_id': {'type': ['string', 'null'], 'maxLength': 256},
        'protocol': {'type': ['integer', 'null'], 'minimum': 1, 'maximum': 9},
        'transmit_id': {'type': ['string', 'null'], 'maxLength': 8},
        'response_ecu': {'type': ['string', 'null'], 'maxLength': 8},
        'session_action': {'type': ['string', 'null'], 'enum': [None, 'none', 'extended', 'programming']},
        'application_response': {'type': ['string', 'null'], 'maxLength': 16384},
        'outcome': {'type': ['string', 'null'], 'enum': [None, 'reply', 'no_data', 'timeout', 'gateway_restricted']},
        'prerequisites': {'type': ['array', 'null'], 'maxItems': 16, 'items': {'type': 'object', 'additionalProperties': False,
            'properties': {'request': {'type': 'string', 'maxLength': 6}, 'outcome': {'type': 'string', 'enum': ['reply', 'no_data', 'timeout']},
                           'application_response': {'type': 'string', 'maxLength': 16384}, 'protocol': {'type': 'integer', 'minimum': 1, 'maximum': 9},
                           'transmit_id': {'type': 'string', 'maxLength': 8}, 'response_ecu': {'type': 'string', 'maxLength': 8}},
            'required': ['request', 'outcome', 'application_response', 'protocol', 'transmit_id', 'response_ecu']}}},
        ['operation', 'recipe_id', 'protocol', 'transmit_id', 'response_ecu', 'session_action', 'application_response', 'outcome', 'prerequisites']),
    tool('diagnostic_toyota_configuration', 'Inspect all 18 pinned Camry/Corolla/RAV4 checkpoint preparations, paged ten EPA rows at a time. Exact source graph/frame/entry numeric examples and opendbc ECU firmware remain separate from installed engine/ECU joins. Source vehicle IDs and VIN11 matches do not establish year/fitment. Read only; no automatic enhanced polling.', {'dataset':{'type':'string','enum':list(toyota_recipes.DATASETS)}, 'year':{'type':'integer','enum':list(toyota_recipes.YEARS)}, 'epa_id':STRING, 'offset':{'type':'integer','minimum':0,'maximum':1000}}, ['dataset','year']),
    tool('diagnostic_traverse_configuration', 'Inspect exact US Traverse2009-2026 EPA rows and manufacturer matrix facts independently. Optional exact fact selector preserves grouped transmissions and unresolved installed ECU/calibration joins. Separate thermal routes, quantity holds and module gaps; no connection.', {'year':{'type':'integer','enum':list(traverse_recipes.YEARS)},'epa_id':STRING,'fact_id':STRING}, ['year']),
    tool('diagnostic_traverse_source_response', 'Interpret supplied application bytes for an exact non-held Traverse source-year recipe, observed11-bit CAN protocol and transmit/response ECU. Debug/unsupported/missing-year/quantity states are held; no installed fitment or selected vehicle value. No adapter IO.', {'recipe_id':STRING,'year':{'type':'integer','enum':list(traverse_recipes.YEARS)},'protocol':{'type':'integer','enum':[6,8]},'transmit_id':STRING,'response_ecu':STRING,'application_response':{'type':'string','maxLength':128},'outcome':{'type':'string','enum':['reply','no_data','timeout','unsupported']}}, ['recipe_id','year','protocol','transmit_id','response_ecu']),
    tool('diagnostic_montero_configuration', 'Inspect exact US Montero 2000-2006 EPA rows and historical manufacturer PCM/ROM facts. Montero Sport and foreign aliases stay separate; enhanced engine, transmission, ABS, SRS and body read bindings remain explicit gaps.', {'year':{'type':'integer','enum':list(montero_recipes.YEARS)},'epa_id':STRING}, ['year']),
    tool('diagnostic_montero_identity', 'Match supplied exact year/market/PCM/engine and optional A/T ROM labels to historical Mitsubishi facts. A match is not a wire identity, installed configuration binding, read recipe or update recommendation.', {'year':{'type':'integer','enum':list(montero_recipes.YEARS)},'market':{'type':'string','enum':['US_unspecified','Puerto_Rico']},'PCM_part':STRING,'engine_ROM':STRING,'AT_ROM':STRING}, ['year','market','PCM_part','engine_ROM']),
    tool('diagnostic_montero_mut_source', 'Interpret source-only libmut raw two-byte serial replies; Montero fitment is unproven. One-byte requests, 15625-baud OpenPort source requirements and unchecked first reply byte remain visible. Never connects, polls or returns a selected vehicle value.', {'recipe_id':STRING,'request_hex':STRING,'reply_hex':{'type':'string','maxLength':16},'controller':{'type':'string','enum':['engine','transmission','ABS','SRS','body']},'outcome':{'type':'string','enum':['reply','timeout','no_data']}}, ['recipe_id','request_hex','reply_hex','controller']),
    tool('diagnostic_silverado_configuration', 'Inspect six pinned Silverado checkpoint preparations, paged ten EPA rows at a time. Exact source OS/VPW/CAN recipes remain separate from unresolved installed engine/transmission/controller joins and missing modules. Read only.', {'year':{'type':'integer','enum':list(silverado_recipes.YEARS)}, 'epa_id':STRING, 'offset':{'type':'integer','minimum':0,'maximum':1000}}, ['year']),
    tool('diagnostic_silverado_controller_read', 'Qualify one pinned P01/P59 VPW PID recipe using supplied ATH1 identity including CRC. Requires unique3C0A exact literal source OS; optional3C0B is allowed only afterFFFFFFFF. Optional metric text is decoded only after source controller/OS gate. Unknown/conflicting identities stay unresolved. No adapter IO, RAM/kernel/security/clear/write or installed fitment claim.', {'parameter':STRING,'identity_capture':{'type':'string','maxLength':131072},'metric_capture':{'type':'string','maxLength':131072},'fallback_capture':{'type':'string','maxLength':131072},'unit':STRING,'controller_family':{'type':'string','enum':['P01','P59']},'protocol':{'type':'integer','enum':[2]}}, ['parameter','identity_capture']),
    tool('diagnostic_silverado_can_recipe', 'Interpret exact source CAN application bytes with explicit Silverado checkpoint/protocol/route. Source debug and missing installed identity stay visible; compact extended routes are held. No connection or automatic enhanced polling.', {'recipe_id':STRING,'year':{'type':'integer','enum':list(silverado_recipes.YEARS)},'protocol':{'type':'integer','minimum':1,'maximum':9},'transmit_id':STRING,'response_ecu':STRING,'application_response':{'type':'string','minLength':2,'maxLength':128}}, ['recipe_id','year','protocol','transmit_id','response_ecu','application_response']),
    tool('diagnostic_ford_configuration', 'Inspect pinned F-150/Explorer checkpoint preparation, paged ten EPA rows at a time. Exact source selectors/replays remain separate from unresolved installed engine/PCM/ROM joins. Optional exact EPA_id must belong to this checkpoint. No inferred diesel/sibling fitment, automatic polling, vehicle connection or health verdict.', {'dataset': {'type':'string','enum':list(ford_recipes.DATASETS)}, 'year': {'type':'integer','enum':list(ford_recipes.YEARS)}, 'epa_id':STRING, 'offset':{'type':'integer','minimum':0,'maximum':1000}}, ['dataset','year']),
    tool('diagnostic_ford_read_recipe', 'Interpret supplied application bytes with an exact reviewed Ford source recipe, protocol and complete response route. Checks source bundle integrity, echo and geometry; vendor formula issues remain held. Result is a source numeric candidate, never a selected value for an installed engine/PCM/ROM. No vehicle IO or writes.', {'recipe_id':STRING, 'protocol':{'type':'integer','minimum':1,'maximum':9}, 'transmit_id':STRING, 'response_ecu':STRING, 'application_response':{'type':'string','minLength':2,'maxLength':128}}, ['recipe_id','protocol','transmit_id','response_ecu','application_response']),
    tool('diagnostic_toyota_vin', 'Match caller-supplied VIN syntax against reviewed Toyota first11-byte source patterns. All five fields required: exact region, VIN, paired nullable category_id/route_selector, offset. Null pair scans all source categories; exact pair filters source claims. Pages20; counts and candidate gate use all matches. Preserves duplicate rows, target0, missing targets and missing regional category/route chains. Unique source candidate is not installed engine/ECU fitment; no year/manufacturer/check-digit validation or observed identity. No vehicle I/O, polling or programming. Ordinary tool history applies.', {'region':{'type':'string','enum':['NA','EU','JP']}, 'vin':{'type':'string','minLength':17,'maxLength':17}, 'category_id':{'type':['integer','null'],'minimum':1,'maximum':65535}, 'route_selector':{'type':['integer','null'],'minimum':0,'maximum':255}, 'offset':{'type':'integer','minimum':0,'maximum':100000}}, ['region','vin','category_id','route_selector','offset']),
    tool('diagnostic_toyota_vehicle', 'Discover bounded Toyota source vehicle types or their exact ordered install-set/category/route associations. operation vehicles searches a literal label substring with vehicle_type null; connections requires exact source vehicle_type and empty query. Offset pages20 results. Checks source/provenance; missing owners, categories, nullable addresses and unrecovered transport semantics remain visible. Source IDs/generations are not model years. No inferred engine/ECU, generic ELM, service/session, sensor support, live scan or vehicle command.', {'operation': {'type':'string','enum':['vehicles','connections']}, 'region': {'type':'string','enum':['NA','EU','JP']}, 'query': {'type':'string','maxLength':128}, 'vehicle_type': {'type':['integer','null'],'minimum':1,'maximum':65535}, 'offset': {'type':'integer','minimum':0,'maximum':100000}}, ['operation','region','query','vehicle_type','offset']),
    tool('diagnostic_honda_configuration', 'Inspect twelve Honda checkpoint preparations and exact EPA variants in ten-row pages. Source engine/transmission claims, opendbc firmware hints and selected read recipes remain separate; no installed engine/ECU/CVT bridge, automatic polling or vehicle connection.', {'dataset':{'type':'string','enum':list(honda_recipes.DATASETS)},'year':{'type':'integer','enum':list(honda_recipes.YEARS)},'epa_id':STRING,'offset':{'type':'integer','minimum':0,'maximum':1000}}, ['dataset','year']),
    tool('diagnostic_honda_legacy_layout', 'Inspect17 selected older Honda proprietary9600-baud source channel layouts,18 private ELM-emulator bit claims and arithmetic/framing issues. Author reports P2T/P30, with no US model/year/engine binding. Source evidence is rechecked; generic ELM access and HDS HONDA-family equivalence are not established. No vehicle I/O or upstream execution.', {}),
    tool('diagnostic_honda_legacy_reply', 'Interpret one supplied raw older Honda proprietary reply for one of four reviewed20/05 read rows. Exact5-byte request and19-byte reply include checksums; no echo or transport text. Explicit source RPM variant, strict header/length/checksum, no inferred row/ECU association. Keeps integer-division bugs and holds AVR overflow/missing units. Independent decimal source equations are not AVR float equivalence, healthy values or installed vehicle fitment. Private emulator21/22/24 commands and programming are outside this tool.', {'request_hex': {'type':'string','minLength':10,'maxLength':10}, 'reply_hex': {'type':'string','minLength':2,'maxLength':38}, 'rpm_variant': {'type':'string','enum':list(honda_legacy.VARIANTS)}}, ['request_hex','reply_hex','rpm_variant']),
    tool('diagnostic_toyota_did_signals', 'Search bounded exact Toyota source region/category/DID descriptors in a hash-verified local catalog. DID membership determines the application identifier; alternate_did is separate metadata. P5 numeric calculations have a separate supplied-response tool; P6 remains held. No year/engine, route/session, installed sensor, healthy or acquisition claim.', {'region':{'type':'string','enum':['NA','EU','JP']},'category_id':{'type':'integer','minimum':1,'maximum':65535},'did':{'type':'integer','minimum':0,'maximum':65535},'query':{'type':'string','maxLength':128},'limit':{'type':'integer','minimum':1,'maximum':20}}, ['region','category_id']),
    tool('diagnostic_toyota_did_signal', 'Calculate one supplied 62/DID application reply with exact region/category/DID/definition membership and pinned P5 MSB0 integer arithmetic. Keeps alternate DID separate, divides toward zero before offset/decimal point, and blocks states, missing units, unsupported widths/decoders and ambiguous selectors. Classic CAN6..9 only. No native DLL agreement, route/session, ECU/model-year fitment, healthy verdict, connection or vehicle command.', {'region':{'type':'string','enum':['NA','EU','JP']},'category_id':{'type':'integer','minimum':1,'maximum':65535},'did':{'type':'integer','minimum':0,'maximum':65535},'definition_id':{'type':'integer','minimum':1,'maximum':10000000},'protocol':{'type':'integer','minimum':1,'maximum':9},'application_response':{'type':'string','minLength':2,'maxLength':8196}}, ['region','category_id','did','definition_id','protocol','application_response']),
    tool('diagnostic_toyota_legacy_read', 'Interpret exact local Toyota P3/P4 source entry and selector0x6B frame over supplied application bytes. All fields required. Exact category/frame membership and PID-patched request checked, including Service01/21; P3 strips full source request length, P4 expands nonzero support bytes without bitmasking. P4 requires supplied support_hex, P3 requires null. Optional source vehicle_type/connection_id must be paired and match exact source vehicle/connection/category graph; operation and connection comm-set fields remain separate; null means no vehicle graph claim. live_pid applies special conversion; freeze_basic demonstrates basic scalar arithmetic on this PID payload, not freeze-frame acquisition. Packed-time display is structured, not a decimal scalar or GUI equivalence. Dynamic/support/state/exception cases held. Selected value, installed engine/ECU and health stay null. Transport, protocol and support-cache association remain unverified. No connection, writes or automatic polling.', {'region': {'type': 'string', 'enum': ['NA', 'EU', 'JP']}, 'category_id': {'type': 'integer', 'minimum': 1, 'maximum': 65535}, 'entry_id': {'type': 'integer', 'minimum': 1, 'maximum': 10000000}, 'protocol_family': {'type': 'string', 'enum': ['p3', 'p4']}, 'frame_id': {'type': 'integer', 'minimum': 1, 'maximum': 10000000}, 'conversion_context': {'type': 'string', 'enum': ['live_pid', 'freeze_basic']}, 'request_hex': {'type': 'string', 'minLength': 4, 'maxLength': 510}, 'application_response_hex': {'type': 'string', 'minLength': 2, 'maxLength': 8196}, 'support_hex': {'type': ['string', 'null'], 'minLength': 2, 'maxLength': 510}, 'vehicle_type': {'type': ['integer', 'null'], 'minimum': 1, 'maximum': 65535}, 'connection_id': {'type': ['integer', 'null'], 'minimum': 1, 'maximum': 10000000}}, ['region', 'category_id', 'entry_id', 'protocol_family', 'frame_id', 'conversion_context', 'request_hex', 'application_response_hex', 'support_hex', 'vehicle_type', 'connection_id']),
    tool('diagnostic_toyota_legacy_signals', 'Search hash-verified local older Toyota layout metadata by exact source region/category and optional entry ID. Bounded numeric/layout facts only, no OEM help/DTC/state corpus. Source PID is not a resolved service or request. Preserves support, exception and dynamic-field counts; bit order, conversion execution, route and model-year fitment remain unestablished. No measurement interpretation, connection or vehicle command.', {'region': {'type':'string','enum':['NA','EU','JP']}, 'category_id': {'type':'integer','minimum':1,'maximum':65535}, 'query': {'type':'string','maxLength':128}, 'entry_id': {'type':'integer','minimum':1,'maximum':10000000}, 'limit': {'type':'integer','minimum':1,'maximum':20}}, ['region','category_id']),
    tool('diagnostic_honda_signals', 'Search bounded selected Honda source identifiers/units in a hash-verified local database; no OEM descriptions/help export. Exact source system only, no model-year binding, discovery, writes or connection. HONDA/DIAG-H differs from VKWP. Results are source selectors, not installed sensors.', {'system': STRING, 'query': {'type':'string','maxLength':128}, 'identifier': {'type':'integer','minimum':0,'maximum':65535}, 'limit': {'type':'integer','minimum':1,'maximum':20}}, ['system']),
    tool('diagnostic_honda_signal', 'Interpret one supplied application reply with an exact Honda system/identifier/signal selector and hash-checked local numeric facts. VCAN protocols6..9 and VKWP4/5 only; older HONDA/DIAG-H is separate. Retains raw masks/converter facts and blocks missing/ambiguous/default-zero/unsupported conversions and state prose. No model-year/ECU binding, healthy verdict, automatic poll or vehicle connection.', {'system':STRING,'identifier':{'type':'integer','minimum':0,'maximum':65535},'signal':{'type':'integer','minimum':0,'maximum':1000000},'protocol':{'type':'integer','minimum':1,'maximum':9},'application_response':{'type':'string','minLength':2,'maxLength':8192},'converter_id':{'type':'integer','minimum':0}}, ['system','identifier','signal','protocol','application_response']),
    tool("diagnostic_plan_metric", "Interpret supplied application bytes with one exact source-year read-plan candidate. Select dataset/year/signal_id/qualified command_id from read-plan lookup or a named card. Checks original formula/license and compiled definition, source preparation gates, explicit protocol/transmit/response route, service echo and quantity. No adjacent-year, engine/ECU, bitrate or healthy inference; debug/support/source issues and source null policies remain visible. Compiled upstream replay counts are not revalidated by this lookup. No connection or automatic polling.", {"dataset": STRING, "year": {"type": "integer", "minimum": 2000, "maximum": 2026}, "signal_id": {"type": "string", "minLength": 1, "maxLength": 128}, "command_id": {"type": "string", "minLength": 1, "maxLength": 512}, "protocol": {"type": "integer", "minimum": 1, "maximum": 9}, "transmit_id": {"type": "string", "minLength": 3, "maxLength": 8}, "response_ecu": {"type": "string", "minLength": 3, "maxLength": 8}, "application_response": {"type": "string", "minLength": 2, "maxLength": 8190}, "receive_extension": {"type": "integer", "minimum": 0, "maximum": 255}}, ["dataset", "year", "signal_id", "command_id", "protocol", "transmit_id", "response_ecu", "application_response"]),
    tool("diagnostic_elm_parameters", "Interpret a supplied ELM AT PPS reply after checking the retained manufacturer reference. Keeps stored values, enable flags, missing slots and protocol5 fast-init timing candidates separate from actual timing and support. PPS lists unsupported slots too; version strings and report completeness do not prove command, bus or module capability. No connection, parameter write, reset or diagnostic request is performed.", {"text": {"type": "string", "minLength": 1, "maxLength": 4096}, "version_claim": {"type": "string", "minLength": 1, "maxLength": 128}}, ["text"]),
    tool("diagnostic_decode_emission_faults", "Interpret supplied classic OBD Service03/07/0A DTCs or one Service02 PID/frame response. Exactly one of payload/ATH1 text. Verifies pinned source/license evidence. Separates CAN counts from legacy three-slot fragments; preserves raw per-ECU replies, duplicates, negatives, pending NRC78 and malformed replies. Legacy Service0A stays unreviewed. Frame00 supports cause DTC, support bitmaps and the 24 reviewed core formulas with existing source issues. Additional manufacturer frames stay raw. Stored-frame validity, identity, support and health are not inferred. No connection or writes.", {"protocol": {"type": "integer", "minimum": 1, "maximum": 9}, "request": {"type": "string", "minLength": 2, "maxLength": 6}, "payload": {"type": "string", "minLength": 2, "maxLength": 8190}, "text": {"type": "string", "maxLength": 131072}, "receive_extension": {"type": "integer", "minimum": 0, "maximum": 255}}, ["protocol", "request"]),
    tool("diagnostic_coverage_card", "Read a prepared named US vehicle/year planning matrix: retained EPA variants, 24 shared standard formula statuses, source-review issues, implementation gaps, adapter requirements and separate transmission/ABS/SRS/body tasks. Only explicitly materialized model years have cards. This is not complete vehicle support; no physical test gate or percentage target. Compiled input hashes are build-time evidence, not rechecked by this lookup.", {"dataset": STRING, "year": {"type": "integer", "minimum": 2000, "maximum": 2026}}, ["dataset", "year"]),
    tool("diagnostic_core_metric", "Interpret supplied Service01 application bytes using one of the 24 named core measurement definitions. Verifies original OBDb source/license and pinned python-OBD reference evidence and the compiled definition. Requires exact positive service/PID and quantity bytes; retains negative replies, source null rules and unresolved sentinel/timing-prose differences. No inferred protocol route, ECU support, healthy ranges or connection. Original source value is retained; reference arithmetic alternatives never replace it.", {"request": {"type": "string", "minLength": 4, "maxLength": 4}, "application_response": {"type": "string", "minLength": 2, "maxLength": 1024}}, ["request", "application_response"]),
    tool("diagnostic_xgauge", "Interpret supplied application bytes using an explicit ScanGauge Ford PWM/CAN/7.3L/6.0L or GM VPW/CAN recipe. Exact protocol/transmit/response route required; GM physical replies use independently reviewed target/tester reversal. Optional GM trailing01 request variants stay explicit and are never sent. Retains decimal scales, rational arithmetic, engine/transmission qualifiers, negative replies and blocked source conflicts, including high-bit Ford1E1C signedness. Verifies retained source evidence. No vehicle fitment, device rounding emulation, health, connection or writes.", {"recipe_id": STRING, "protocol": {"type": "integer", "enum": [1, 2, 6, 8]}, "transmit_id": {"type": "string", "minLength": 3, "maxLength": 6}, "response_ecu": {"type": "string", "minLength": 3, "maxLength": 6}, "application_response": {"type": "string", "minLength": 2, "maxLength": 1024}, "year": {"type": "integer", "minimum": 2000, "maximum": 2026}, "boost_zero_psi": NUMBER}, ["recipe_id", "protocol", "transmit_id", "response_ecu", "application_response"]),
    tool("diagnostic_toyota_hybrid", "Interpret supplied application bytes using explicitly selected BETSY NHW20 14-block battery or compact INF-page layout. Exact requests and 7EB battery/7EA INF response routes only. Keeps raw words, quantity formulas, negative responses and zero/nonzero INF values; INF ownership and health remain unknown. No inferred 15-block/spillover, Gen3, session entry, connection or writes. Verifies pinned source/license evidence. Physical validation is deferred, not required for data preparation.", {"profile_id": {"type": "string", "enum": [toyota_hybrid.PROFILE]}, "request": {"type": "string", "enum": list(toyota_hybrid.REQUESTS)}, "response_ecu": {"type": "string", "enum": ["7EB", "7EA"]}, "application_response": {"type": "string", "minLength": 2, "maxLength": 1024}}, ["profile_id", "request", "response_ecu", "application_response"]),
    tool("diagnostic_gm_can_monitor", "Inspect one supplied classic CAN Service06 application response using twelve reviewed GM GMLAN caveats. Keep raw MID/TID/UAS words and alternatives; explicit year/model/engine-liter/VIN-code/SS qualifiers are claims, not installed ECU bindings. Exact source UAS IDs gate signed/unit-aware corrections: divide all fields, multiply only test count or multiply/clamp kPa; incorrect/missing scope stays unresolved. Preserve possible aliases, invalid tests, equality-can-fail warnings and uncorrected footnote6C/tableC6 conflict. Verifies pinned PDF per call. No legacy Class2, J1979-2 transport, completion/freshness/health, connection or writes.", {"payload": {"type": "string", "minLength": 2, "maxLength": 1024}, "protocol": {"type": "integer", "minimum": 6, "maximum": 9}, "year": {"type": "integer", "minimum": 2000, "maximum": 2026}, "model_label": {"type": "string", "minLength": 1, "maxLength": 80}, "engine_liters": {"type": "number", "minimum": 0.5, "maximum": 10}, "vin_engine_code": {"type": "string", "minLength": 1, "maxLength": 1}, "variant": {"type": "string", "minLength": 1, "maxLength": 80}}, ["payload", "protocol", "year"]),
    tool("diagnostic_gm_parameter_documents", "Locate GM publisher diagnostic-document labels by exact year, optional engine RPO, literal label words, category and DTC. DTC mentions have unreviewed roles: fault row versus dependency is unknown. RPO label tokens are candidates; missing tokens stay unknown. Only selected 2000..2007 PDFs are retained; later years have link labels only. Reads compiled references, without rechecking original evidence at lookup. No PID/Mode06 IDs, engine/ECU fitment, healthy ranges, connection or writes.", {"year": {"type": "integer", "minimum": 2000, "maximum": 2026}, "engine_rpo": {"type": "string", "minLength": 3, "maxLength": 3}, "query": {"type": "string", "maxLength": 128}, "unit": {"type": "string", "enum": ["engine", "transmission", "combined"]}, "dtc": {"type": "string", "minLength": 5, "maxLength": 5}, "limit": {"type": "integer", "minimum": 1, "maximum": 100}}, ["year"]),
    tool("diagnostic_gm_maf_samples", "Compare supplied MAF sensor frequency samples with two reviewed historical 2006 GM P0102/P0103 criteria. Explicit Hz only; standard MAF g/s cannot be substituted. Engine RPO/year and LM7 nonhybrid or LQ4 non-CNG qualifiers remain required. Supply 1..40 strictly increasing observations, enable quantities and a claimed pre-window enable duration; missing fields stay unknown. Full count comparison requires exact source window, 100ms cadence and enable claims. No ECU scheduling/continuity or fault-state reproduction, verified binding, health, polling or writes. Reads compiled reviewed facts without source revalidation per call.", {"dtc": {"type": "string", "enum": ["P0102", "P0103"]}, "year": {"type": "integer", "minimum": 2000, "maximum": 2026}, "frequency_unit": {"type": "string", "enum": ["Hz"]}, "engine_rpo": {"type": "string", "minLength": 3, "maxLength": 3}, "hybrid": {"type": "boolean"}, "cng": {"type": "boolean"}, "enable_held_seconds_before_window": {"type": "number", "minimum": 0}, "samples": {"type": "array", "minItems": 1, "maxItems": 40, "items": {"type": "object", "properties": {"time_ms": {"type": "integer", "minimum": 0}, "frequency_Hz": {"type": "number", "minimum": 0}, "engine_runtime_seconds": {"type": "number", "minimum": 0}, "engine_rpm": {"type": "number", "minimum": 0}, "system_voltage_V": {"type": "number", "minimum": 0}}, "required": ["time_ms"], "additionalProperties": False}}}, ["dtc", "year", "frequency_unit", "samples"]),
    tool("diagnostic_decode_legacy_monitor", "Decode one legacy Service06 application reply or ATH1 text, protocol 1..5. Text requires requested_tid; supply exactly one of payload/text. Retains one TID/TLT-CID/value/limit per seven-byte reply and FF availability filler. Preserve full wire TLT/CID and low-seven component ID separately; no automatic mapping to GM/Ford table labels. Keeps separate ECUs, duplicates, negative/unmatched/malformed replies and unchecked legacy checksums. No CAN MID/TID/UAS decoding, inferred scaling, limit pairing/comparison, completion/freshness, health, ECU fitment, connection or writes.", {"protocol": {"type": "integer", "minimum": 1, "maximum": 5}, "payload": {"type": "string", "minLength": 2, "maxLength": 14}, "text": {"type": "string", "maxLength": 131072}, "requested_tid": {"type": "integer", "minimum": 0, "maximum": 255}}, ["protocol"]),
    tool("diagnostic_gm_class2_monitor", "Inspect historical GM Class2 monitor caveats using literal manufacturer table TID/CID labels; CID bit 7 is not normalized. Missing model/year/engine/VIN-code, variant or equipment qualifiers stay unknown. Optional extracted raw fields support source replacement-threshold comparisons. Supply P0446 set-status separately from P0450 current-active status; omission is unknown. Verifies pinned manufacturer PDF. No CAN Mode06, wire parsing, ratio scaling, completion/ECU/health proof, connection or writes.", {"year": {"type": "integer", "minimum": 2000, "maximum": 2026}, "tid": {"type": "string", "minLength": 2, "maxLength": 2}, "cid": {"type": "string", "minLength": 2, "maxLength": 2}, "layout": {"type": "string", "enum": ["j1850_class2_table"]}, "model_label": {"type": "string", "minLength": 1, "maxLength": 80}, "engine_liters": {"type": "number", "minimum": 0.5, "maximum": 10}, "vin_engine_code": {"type": "string", "minLength": 1, "maxLength": 1}, "variant": {"type": "string", "minLength": 1, "maxLength": 80}, "truck": {"type": "boolean"}, "parallel_hybrid": {"type": "boolean"}, "table_limit_type": {"type": "string", "enum": ["0-High", "1-Low", "0-Low"]}, "raw_value": {"type": "integer", "minimum": 0, "maximum": 65535}, "raw_limit": {"type": "integer", "minimum": 0, "maximum": 65535}, "p0446_set": {"type": "boolean"}, "p0450_currently_active": {"type": "boolean"}}, ["year", "tid", "cid", "layout"]),
    tool("diagnostic_decode_kw1281", "Decode one separated ECU KW1281 E7 measuring block with length/counter/title/body/03 retained and echo/complement bytes removed. Group 1..255 and controller address are supplied claims; this response echoes neither. Checks framing, optional exact expected_counter and complete format/A/B triples. Preserves unknown types, NAK/ACK and other block titles. Numeric format/unit does not identify a named sensor or US engine/ECU binding; group zero uses another layout. No K-line timing/handshake validation, connection, session entry or writes. Verifies pinned source/license bytes.", {"block_hex": {"type": "string", "minLength": 8, "maxLength": 2048}, "group_number": {"type": "integer", "minimum": 1, "maximum": 255}, "controller_address": {"type": "integer", "minimum": 1, "maximum": 127}, "expected_counter": {"type": "integer", "minimum": 0, "maximum": 255}}, ["block_hex", "group_number", "controller_address"]),
    tool("diagnostic_reader_profile_decode", "Decode one supplied application response with an exact pinned OBD2 Logger profile/signal and explicit response ECU. Retain positive service/PID echo; remove CAN/ISO-TP framing first. Reports source-tested vehicle separately from wider declared years. Disputed voltage/current/temperature definitions and unidentified raw DIDs yield blocked results. Other arithmetic values remain source candidates, not verified US engine/ECU fitment or healthy ranges. No session entry, connection, polling or writes; verifies pinned source/license evidence at each call.", {"profile_id": STRING, "signal_id": STRING, "response_ecu": {"type": "string", "minLength": 3, "maxLength": 8}, "application_response": {"type": "string", "minLength": 2, "maxLength": 8190}}, ["profile_id", "signal_id", "response_ecu", "application_response"]),
    tool("diagnostic_readiness", "Read the compiled evidence-gate audit for one priority US nameplate/year. Reports source integrity, source year claims, decoder, compiled examples, support conflicts, addressing and acquisition gaps separately. Missing engine/ECU bindings and actual bus/adapter proof remain unknown, not zero-percent or ready. Preparation percentages cover OBDb read-plan candidates; additional_source_definitions separately inventories SSM/VPW and reader-profile scope, decode/quantity issues and runtime selectors without a readiness promotion. Physical validation is separate and does not gate data preparation; prepared-data counts are not complete all-engine coverage. No vehicle connection or build-time evidence revalidation at lookup.", {"dataset": STRING, "year": {"type": "integer", "minimum": 2000, "maximum": 2026}}, ("dataset", "year")),
    tool("diagnostic_match_nissan_ecm_part", "Compare exact supplied CONSULT-II reported ECM part numbers against ten historical 2003 US Nissan Altima/Sentra QR25DE configurations (NTB06-051). Keeps duplicate/unknown inputs and configuration conflicts; absence of equipment wording remains unknown. Source numbers are current-in-the-2006-table, not updated targets, hardware identity, Mode09 CALIDs or five-character ROM ECUIDs. Includes the later manufacturer policy correction. Reads compiled references without rechecking PDF files. No latest-software, campaign/VIN eligibility, metric fitment, repair or programming verdict; no connection or writes.", {"dataset": {"type": "string", "enum": list(nissan_ecm.DATASETS)}, "year": {"type": "integer", "minimum": 2000, "maximum": 2026}, "part_numbers": {"type": "array", "minItems": 1, "maxItems": 64, "items": {"type": "string", "minLength": 1, "maxLength": 32}}, "engine": {"type": "string", "minLength": 1, "maxLength": 32}, "transmission": {"type": "string", "enum": ["A/T", "M/T"]}, "gears": {"type": "integer", "minimum": 1, "maximum": 10}, "ascd": {"type": "boolean"}, "immobilizer": {"type": "boolean"}}, ["dataset", "year", "part_numbers"]),
    tool("diagnostic_decode_standard_obd", "Decode supplied Service 01 supported-PID bitmap or PID 01 readiness application bytes/ATH1 text for classic CAN or legacy OBD. Exactly one of payload/text; text also requires requested_pid. Keeps ECU replies, raw unknown bits, duplicates, negative/malformed replies and incomplete streams. Unavailable monitors have null completion. No enhanced OEM support, inspection pass, recent-clear or health inference; no live connection or writes. PID 41 is outside the reviewed scope.", {"protocol": {"type": "integer", "minimum": 1, "maximum": 9}, "payload": {"type": "string", "minLength": 2, "maxLength": 8190}, "text": {"type": "string", "maxLength": 131072}, "requested_pid": {"type": "integer", "enum": list(standard_obd.PIDS)}, "receive_extension": {"type": "integer", "minimum": 0, "maximum": 255}}, ["protocol"]),
    tool("diagnostic_match_toyota_calibration", "Compare exact calibration IDs supplied from one ECU with selected historical Toyota 2GR-FE bulletin configurations. Preserves previous/new-in-that-revision roles, unknown IDs and the DTC rule, including disqualifying other DTCs. Does not determine latest software, ECU identity, update eligibility, metric compatibility or a repair diagnosis. No connection, firmware or programming.", {"dataset": {"type": "string", "enum": list(toyota_calibrations.DATASETS)}, "year": {"type": "integer", "minimum": 2000, "maximum": 2026}, "calibration_ids": {"type": "array", "minItems": 1, "maxItems": 64, "items": {"type": "string", "minLength": 1, "maxLength": 16}}, "engine": {"type": "string", "minLength": 1, "maxLength": 64}, "drivetrain": {"type": "string", "minLength": 1, "maxLength": 64}, "dtcs": {"type": "array", "maxItems": 1000, "items": {"type": "string", "minLength": 5, "maxLength": 5}}}, ["dataset", "year", "calibration_ids"]),
    tool("diagnostic_decode_can_calibration", "Decode supplied CAN Mode 09 PID 04 calibration-ID or PID 06 verification-number responses with the 49 service byte, or ATH1 ELM text. Exactly one of payload/text. Checks count and fixed widths; preserves raw bytes, duplicates, separate ECUs, case and spaces. Only trailing NUL padding is excluded from CALID display. CVNs are opaque bytes, not authenticity checks; no pairing across responses/ECUs is inferred. No connection or ECU writes.", {"protocol": {"type": "integer", "minimum": 6, "maximum": 9}, "payload": {"type": "string", "minLength": 2, "maxLength": 8190}, "text": {"type": "string", "maxLength": 131072}, "requested_pid": {"type": "integer", "enum": [4, 6]}, "receive_extension": {"type": "integer", "minimum": 0, "maximum": 255}}, ["protocol"]),
    tool("diagnostic_calibration_candidates", "Filter historical Subaru J2534 package references from the April 2016 manufacturer table by exact model year and supplied source fields. Pack Number is NOT an installed SSM ROM ID, OBD calibration ID or interchangeable firmware. Unknown configuration fields and multiple revisions stay visible. Historical DTC/campaign links are not a diagnosis. No firmware download, latest-update inference, eligibility determination, ECU writes or connection.", {"dataset": {"type": "string", "enum": sorted(set(subaru_calibrations.MODELS.values()))}, "year": {"type": "integer", "minimum": 2000, "maximum": 2026}, "engine_liters": {"type": "number", "minimum": 1, "maximum": 6}, "aspiration": STRING, "transmission": STRING, "specification": STRING, "unit": STRING, "pack_number": STRING, "limit": {"type": "integer", "minimum": 1, "maximum": 100}}, ["dataset", "year"]),
    tool("diagnostic_status", "Get US 2000+ catalog counts, source-present versus catalog-ready coverage, missing nameplates and validation limits. No vehicle is connected.", {}),
    tool("diagnostic_sources", "List registered sources, extraction methods, vehicle scope, licenses and limits. A reference or candidate is not imported/verified coverage.", {"query": STRING}),
    tool("diagnostic_search", "Search attributed OBD measurement definitions. Retain debug flags and year/ECU filters. Requests are source claims, not proven vehicle support.", {"query": STRING, "dataset": STRING, "limit": {"type": "integer", "minimum": 1, "maximum": 100}}, ["query"]),
    tool("diagnostic_reference_search", "Search separate reference types: passive CAN, DTC descriptions, Subaru SSM/GM logger parameters, legacy Chrysler CCD/SCI, ECU firmware fingerprints/platforms/query references and layouts/calibration references, EV polls and DOE/EPA US test configurations. These references do not establish ECU compatibility or ready-to-execute requests.", {"query": STRING, "kind": STRING, "limit": {"type": "integer", "minimum": 1, "maximum": 100}}, ["query"]),
    tool("diagnostic_year_evidence", "Inspect upstream response fixtures for one dataset and model year. Shows matched expected values, mismatches and unsupported cases with exact source links. Passing examples do not prove all engines/ECUs in that year or vehicle testing here.", {"dataset": STRING, "year": {"type": "integer", "minimum": 2000, "maximum": 2026}, "command_id": STRING, "limit": {"type": "integer", "minimum": 1, "maximum": 100}}, ["dataset", "year"]),
    tool("diagnostic_read_plans", "Find source-replayed metric read candidates for an exact vehicle dataset and year. Includes requests, ECU addresses, formula, adapter gaps, debug flags and conflicting support evidence. No live execution; does not prove all trims/engines or bus bitrate.", {"dataset": STRING, "year": {"type": "integer", "minimum": 2000, "maximum": 2026}, "query": STRING, "limit": {"type": "integer", "minimum": 1, "maximum": 100}}, ["dataset", "year"]),
    tool("diagnostic_vehicle_context", "Inspect one exact dataset/year: attributed generation date candidates, DOE/EPA US engine/transmission/fuel configurations, exact-label/year source ECU platform references and replay counts. Flags overlapping/open-ended generation claims. These sources do not bind metrics to engines or ECU software; does not establish compatibility or readiness.", {"dataset": STRING, "year": {"type": "integer", "minimum": 2000, "maximum": 2026}, "limit": {"type": "integer", "minimum": 1, "maximum": 100}}, ["dataset", "year"]),
    tool("diagnostic_ecu_identity", "Compare supplied ECU firmware evidence to exact pinned opendbc ECU/address/subaddress/version bytes. Supply final application response bytes AFTER the source query's expected prefix is removed; keep padding and format bytes. Reports consistent partial candidates, shared matches, unknowns and contradictions. No acquisition, vehicle verification, metric compatibility, sessions or writes.", {"brand": {"type": "string", "enum": list(identity.BRANDS)}, "observations": {"type": "array", "minItems": 1, "maxItems": 64, "items": {"type": "object", "properties": {"ecu": STRING, "address": {"type": "integer", "minimum": 0, "maximum": 536870911}, "subaddress": {"type": "integer", "minimum": 0, "maximum": 255}, "version_hex": {"type": "string", "minLength": 2, "maxLength": 32768}}, "required": ["ecu", "address", "version_hex"], "additionalProperties": False}}, "limit": {"type": "integer", "minimum": 1, "maximum": 100}}, ["brand", "observations"]),
    tool("diagnostic_decode_signal", "Decode supplied signal-data bytes using an OBDb fmt. CAN/ISO-TP framing and service/PID/DID prefix must already be removed. Returns no healthy/fault verdict.", {"signal": {"type": "object"}, "signal_bytes": {"type": "string", "minLength": 2, "maxLength": 32768}}, ["signal", "signal_bytes"]),
    tool("diagnostic_decode_dtcs", "Decode SAE two-byte DTC identifiers from supplied bytes after response header removal. This is not the UDS three-byte format.", {"payload": {"type": "string", "maxLength": 65536}}, ["payload"]),
    tool("diagnostic_decode_elm", "Decode a supplied ELM capture with ATH1 headers. Keeps ECU responses separate and reports incomplete/negative replies. Protocol numbers 1..5 are legacy, 6..9 classic CAN. Extended addressing requires the explicit receive_extension byte. No live connection is opened.", {"text": {"type": "string", "maxLength": 131072}, "protocol": {"type": "integer", "minimum": 1, "maximum": 9}, "request": STRING, "receive_extension": {"type": "integer", "minimum": 0, "maximum": 255}}, ["text", "protocol"]),
    tool("diagnostic_ssm_profile", "Match a supplied checksum-valid Subaru SSM2 K-line init capture to exact US ECU source definitions and advertised capability bits. Returns read candidates, unsupported/unknown flags and interface requirements. No car connection or ECU writes.", {"init_capture": {"type": "string", "minLength": 12, "maxLength": 2048}, "query": STRING, "limit": {"type": "integer", "minimum": 1, "maximum": 100}}, ["init_capture"]),
    tool("diagnostic_ssm_decode", "Decode one catalog Subaru metric from a supplied SSM2 init capture plus read reply. Exact ECU ID, capability, checksum and byte-address coverage must agree. Caller must associate the capture with the address list; replies do not echo addresses. No live acquisition or fault verdict.", {"init_capture": {"type": "string", "minLength": 12, "maxLength": 2048}, "parameter": STRING, "request_addresses": {"type": "array", "minItems": 1, "maxItems": 84, "items": {"type": "integer", "minimum": 0, "maximum": 16777215}}, "response": {"type": "string", "minLength": 12, "maxLength": 2048}}, ["init_capture", "parameter", "request_addresses", "response"]),
    tool("diagnostic_gm_pid", "Inspect a PCM Logger GM VPW PID request/conversions and optionally decode one recorded physical response without CRC. Validates header, PID echo, length and source OS filter. Does not establish controller/vehicle compatibility or verify CRC. No live read, RAM kernel or flash executor.", {"parameter": STRING, "unit": STRING, "os_id": STRING, "response_without_crc": {"type": "string", "minLength": 14, "maxLength": 256}}, ["parameter"]),
    tool("diagnostic_gm_controller", "Look up an exact decimal GM OS ID or decode a supplied J1850 VPW 3C property reply without CRC. Validates engine/tester header, block echo and 24/32-bit length; retains literal source controller mappings and service-number conflicts. Links only exact-OS logger references. Optional 3C0B fallback requires primary 3C0A=FFFFFFFF. Property names follow P01/P59 conventions, not all controllers. No live connection, kernel, security access or programming.", {"os_id": STRING, "property": {"type": "string", "enum": list(gm_identity.PROPERTIES)}, "response_without_crc": {"type": "string", "maxLength": 128}, "fallback_response_without_crc": {"type": "string", "maxLength": 128}, "limit": {"type": "integer", "minimum": 1, "maximum": 100}}),
    tool("diagnostic_decode_gm_elm", "Decode a supplied ELM ATH1 GM VPW property capture with its CRC byte present. Checks CRC-8/SAE-J1850, engine/tester header, property echo and value length. Keeps negative, mismatched, missing and multiple replies visible; multiple replies yield no selected value. This offline tool opens no connection and does not prove physical acquisition or engine/vehicle fitment.", {"text": {"type": "string", "maxLength": 131072}, "property": {"type": "string", "enum": list(gm_identity.PROPERTIES)}}, ["text"]),
    tool("diagnostic_decode_gm_pid_elm", "Decode a supplied ATH1 GM VPW PID capture including CRC using an exact catalog parameter and conversion unit. Checks J1850 CRC, fixed engine/tester header, PID echo, byte count and optional decimal source OS filter. Preserves negative, missing, mismatched and duplicate replies; multiple replies select no value. Opens no connection and establishes no vehicle fitment or health verdict.", {"text": {"type": "string", "maxLength": 131072}, "parameter": STRING, "unit": STRING, "os_id": STRING}, ["text", "parameter"]),
    tool("diagnostic_ford_monitor_values", "Inspect one reviewed Ford gasoline Mode 06 monitor reference for an exact model year and ID layout. J1850 id_a/id_b are TID/CID; CAN id_a/id_b are MID/TID. Optionally convert already-extracted unsigned 16-bit numeric fields using reviewed J1850 factors. CAN scaling and source contradictions remain blocked. Values keep caller order: no bus framing, limit roles, test completion, health verdict or vehicle fitment is inferred.", {"year": {"type": "integer", "minimum": 2000, "maximum": 2026}, "layout": {"type": "string", "enum": list(ford.LAYOUTS)}, "id_a": {"type": "string", "minLength": 2, "maxLength": 2}, "id_b": {"type": "string", "minLength": 2, "maxLength": 2}, "raw_values": {"type": "array", "minItems": 1, "maxItems": 32, "items": {"type": "integer", "minimum": 0, "maximum": 65535}}}, ["year", "layout", "id_a", "id_b"]),
    tool("diagnostic_decode_can_monitor", "Decode supplied CAN Mode 06 responses with the 46 service byte retained, or ELM ATH1 text. Supply exactly one of payload/text. Uses each record's unit/scaling ID, retaining unknown units, source conflicts, duplicate MID/TID keys and separate ECU responses. Availability bitmaps use a different layout. Protocol must be 6..9; requested_mid is one numeric byte. Numeric comparisons use the reported min/max only; no test completion, vehicle health, model fitment or programming support is inferred. Opens no connection.", {"protocol": {"type": "integer", "minimum": 6, "maximum": 9}, "payload": {"type": "string", "minLength": 2, "maxLength": 32768}, "text": {"type": "string", "maxLength": 131072}, "requested_mid": {"type": "integer", "minimum": 0, "maximum": 255}, "receive_extension": {"type": "integer", "minimum": 0, "maximum": 255}}, ["protocol"]),
    tool("diagnostic_chrysler_ccd", "Decode one supplied legacy Chrysler CCD bus frame, including its ID and additive checksum, using inspected source layouts. Do not include scanner wrapper/timestamp bytes. This is not CAN, PCI, SCI or standard OBD. Exact vehicle/ECU fitment is unknown; no connection or write occurs.", {"frame": {"type": "string", "minLength": 4, "maxLength": 128}}, ["frame"]),
    tool("diagnostic_simos_firmware", "Inspect registered Simos18.1/18.6 or 18.10 firmware layouts; optionally check an owner-prepared binary basename in the server-owned firmware-inputs folder. Checks size, project text, block CRCs and ECM3 where addresses are established. A passing checksum is not ECU compatibility or signature validation. Never modifies files or programs an ECU.", {"family": {"type": "string", "enum": list(firmware.FAMILIES)}, "file_name": {"type": "string", "minLength": 1, "maxLength": 128}, "input_format": {"type": "string", "enum": list(firmware.FORMATS)}}, ["family"]),
    tool("diagnostic_supported_pids", "Decode a standard four-byte supported-PID bitmap from a recorded response; performs no discovery request.", {"base": {"type": "integer", "minimum": 0, "maximum": 224}, "payload": {"type": "string", "minLength": 8, "maxLength": 11}}, ["base", "payload"]),
    tool("diagnostic_battery_summary", "Summarize a simultaneous cell/module voltage snapshot in volts, optional temperatures in Celsius and pack V/A. Does not infer SOH or a fault threshold.", {"cell_voltages": {"type": "array", "minItems": 1, "maxItems": 2000, "items": NUMBER}, "temperatures_c": {"type": "array", "minItems": 1, "maxItems": 2000, "items": NUMBER}, "pack_voltage": NUMBER, "pack_current": NUMBER}, ["cell_voltages"]),
    tool("diagnostic_energy_summary", "Integrate recorded kW against increasing timestamps in seconds, excluding long gaps. Caller must supply positive-discharge/negative-charge convention. No capacity/SOH conclusion.", {"samples": {"type": "array", "minItems": 2, "maxItems": 10000, "items": {"type": "object", "properties": {"seconds": NUMBER, "power_kw": NUMBER}, "required": ["seconds", "power_kw"], "additionalProperties": False}}, "max_gap_seconds": NUMBER}, ["samples"]),
    tool("diagnostic_compare_dtcs", "Compare supplied before/after DTC lists from the same ECU and status. Disappearance alone does not establish repair success.", {"before": {"type": "array", "maxItems": 2000, "items": STRING}, "after": {"type": "array", "maxItems": 2000, "items": STRING}}, ["before", "after"]),
    tool("diagnostic_feature_inventory", "List researched uses, implemented features and remaining prerequisites, including programming/coding support limits.", {}),
]
ONLINE = [tool("vehicle_reference_lookup", "Send the supplied VIN/year or make/model/year to the US NHTSA API for VIN identity, recalls or complaints. Public model-level results do not prove an open recall for a VIN or an ECU fault.", {"kind": {"type": "string", "enum": ["vin", "recalls", "complaints"]}, "vin": STRING, "year": {"type": "integer", "minimum": 2000, "maximum": 2026}, "make": STRING, "model": STRING}, ["kind", "year"], online=True)]


CAPTURE_TOOLS = [
    tool("diagnostic_capture_identity", "Interpret exact retained owner-scoped Service09 InfoType01..06. Full headers, earlier same-header legacy counts, sequences, padding, CAN item counts, VIN syntax/check digit, CALID and opaque CVN remain separate. Checks raw/source hashes and preserves claims. Historical Toyota exact CALID candidates never select vehicle/engine or establish fitment. No connection or write.", {"capture_id":{"type":"string","minLength":64,"maxLength":64},"event_index":{"type":"integer","minimum":0,"maximum":63}}, ["capture_id","event_index"]),
    tool("diagnostic_capture_standard_profile", "Audit one explicitly selected ECU/protocol/address-extension in an owner-scoped retained capture. Keeps declared routes separate, checks bitmap chain ordering and stops on missing/duplicate/negative/malformed replies; never unions different ECUs' advertised PIDs. Retains PID 01 readiness observations, missing replies, incomplete streams, origin and raw hash. This is supplied capability evidence, not authenticated ECU identity, vehicle-wide catalog readiness or inspection eligibility. No connection or write.", {"capture_id": {"type": "string", "minLength": 64, "maxLength": 64}, "protocol": {"type": "integer", "minimum": 1, "maximum": 9}, "ecu": {"type": "string", "minLength": 3, "maxLength": 8}, "receive_extension": {"type": "integer", "minimum": 0, "maximum": 255}}, ["capture_id", "protocol", "ecu"]),
    tool("diagnostic_capture_decode_metric", "Interpret one explicitly selected retained ECU reply with an exact pinned OBDb source dataset/pointer/hash. Verifies raw capture, source/license hashes and compiled formula; checks request echo, source year conditions and supported addressing. Standard SAEJ1979 Service 01 formulas can decode selected legacy/CAN application bytes without adopting CAN template addresses as fitment. Returns a candidate or blocked reasons; retains debug flags and origin. Does not prove engine/ECU metric support or health. Read-only: does not save results or connect.", {"capture_id": {"type": "string", "minLength": 64, "maxLength": 64}, "event_index": {"type": "integer", "minimum": 0, "maximum": 63}, "message_index": {"type": "integer", "minimum": 0, "maximum": 100000}, "definition_dataset": STRING, "definition_pointer": STRING, "source_sha256": {"type": "string", "minLength": 64, "maxLength": 64}}, ["capture_id", "event_index", "message_index", "definition_dataset", "definition_pointer", "source_sha256"]),
    tool("diagnostic_capture_measurements", "Find explicitly saved attributed decoding candidates or blocked results for the server-configured owner. Rechecks retained result/raw/source evidence and index agreement, without reinterpreting historical values using a new decoder. Preserve origin, debug/year conditions and missing engine/ECU fitment. No connection or write.", {"query": {"type": "string", "maxLength": 256}, "dataset": STRING, "year": {"type": "integer", "minimum": 2000, "maximum": 2099}, "limit": {"type": "integer", "minimum": 1, "maximum": 100}}),
    tool("diagnostic_capture_search", "Search retained vehicle/ECU capture summaries for the server-configured owner only. Rechecks immutable raw hashes and index agreement. Vehicle/engine/timestamps remain supplied claims; origin distinguishes simulator and unverified reads. No connection or write.", {"query": {"type": "string", "maxLength": 256}, "dataset": STRING, "year": {"type": "integer", "minimum": 2000, "maximum": 2099}, "limit": {"type": "integer", "minimum": 1, "maximum": 100}}),
    tool("diagnostic_capture_event", "Inspect one retained event for the server-configured owner, including raw ATH1 text, per-ECU application replies, incomplete streams, CAN CALID/CVN and legacy Mode06 observations. Pages messages/incomplete streams in groups of 20 using message_offset and reports next_message_offset. Rechecks raw hash. Same capture membership does not establish engine/metric fitment or physical validation. No writes, live connection or flash support.", {"capture_id": {"type": "string", "minLength": 64, "maxLength": 64}, "event_index": {"type": "integer", "minimum": 0, "maximum": 63}, "message_offset": {"type": "integer", "minimum": 0, "maximum": 100000}}, ["capture_id"]),
]


def validate(value, schema, depth=0):
    if depth > 32:
        raise ValueError("Arguments too deeply nested")
    kind = schema.get("type")
    if isinstance(kind, list):
        for candidate in kind:
            try:
                validate(value, {**schema, 'type': candidate}, depth + 1)
                return
            except ValueError:
                pass
        raise ValueError('Invalid union argument')
    if kind == 'null':
        if value is not None:
            raise ValueError('Expected null')
    if kind == "object":
        if not isinstance(value, dict):
            raise ValueError("Expected object")
        properties = schema.get("properties", {})
        if any(key not in value for key in schema.get("required", [])):
            raise ValueError("Missing required argument")
        if schema.get("additionalProperties") is False and set(value) - set(properties):
            raise ValueError("Unexpected argument")
        for key, item in value.items():
            if key in properties:
                validate(item, properties[key], depth + 1)
    elif kind == "array":
        if not isinstance(value, list) or not schema.get("minItems", 0) <= len(value) <= schema.get("maxItems", 100000):
            raise ValueError("Invalid array")
        for item in value:
            validate(item, schema["items"], depth + 1)
    elif kind == "string":
        if not isinstance(value, str) or not schema.get("minLength", 0) <= len(value) <= schema.get("maxLength", LIMIT):
            raise ValueError("Invalid string")
    elif kind == "boolean":
        if type(value) is not bool:
            raise ValueError("Invalid boolean argument")
    elif kind in ("integer", "number"):
        if type(value) not in ((int,) if kind == "integer" else (int, float)):
            raise ValueError("Invalid numeric argument")
        import math
        if not math.isfinite(value) or not schema.get("minimum", -float("inf")) <= value <= schema.get("maximum", float("inf")):
            raise ValueError("Numeric argument outside range")
    if "enum" in schema and value not in schema["enum"]:
        raise ValueError("Invalid enumeration")


def call(name, arguments, root, online=False, capture_owner=None, capture_root=None):
    data_root = capture_root if capture_root is not None else root
    available = TOOLS + (ONLINE if online else []) + (CAPTURE_TOOLS if capture_owner is not None else [])
    definition = next((t for t in available if t["name"] == name), None)
    if definition is None:
        raise ValueError("Unknown or disabled tool")
    validate(arguments, definition["inputSchema"])
    if name == 'diagnostic_module_reads':
        return module_reads.query(**arguments)
    if name == "diagnostic_capture_identity":
        return standard_identity.retained(data_root, capture_owner, source_root=root, **arguments)
    if name == 'diagnostic_traverse_configuration':
        return traverse_recipes.query(**arguments)
    if name == 'diagnostic_traverse_source_response':
        return traverse_recipes.inspect(**arguments)
    if name == 'diagnostic_montero_configuration':
        return montero_recipes.query(**arguments)
    if name == 'diagnostic_montero_identity':
        return montero_recipes.identify(**arguments)
    if name == 'diagnostic_montero_mut_source':
        return montero_recipes.inspect(**arguments)
    if name == 'diagnostic_silverado_configuration':
        return silverado_recipes.query(**arguments)
    if name == 'diagnostic_silverado_controller_read':
        return silverado_recipes.controller_read(**arguments)
    if name == 'diagnostic_silverado_can_recipe':
        return silverado_recipes.inspect_can(**arguments)
    if name == 'diagnostic_toyota_configuration':
        return toyota_recipes.query(**arguments)
    if name == 'diagnostic_ford_configuration':
        return ford_recipes.query(**arguments)
    if name == 'diagnostic_ford_read_recipe':
        return ford_recipes.inspect(**arguments)
    if name == 'diagnostic_toyota_legacy_read':
        return toyota_legacy_read.inspect(root, **arguments)
    if name == 'diagnostic_toyota_did_signals':
        return toyota_did.search(root, **arguments)
    if name == 'diagnostic_toyota_did_signal':
        return toyota_did.inspect(root, **arguments)
    if name == 'diagnostic_toyota_legacy_signals':
        return toyota_catalog.search(root, **arguments)
    if name == 'diagnostic_toyota_vehicle':
        return toyota_vehicle.inspect(root, **arguments)
    if name == 'diagnostic_toyota_vin':
        return toyota_vin.inspect(root, **arguments)
    if name == 'diagnostic_honda_configuration':
        return honda_recipes.query(**arguments)
    if name == 'diagnostic_honda_legacy_layout':
        return honda_legacy.inventory(root)
    if name == 'diagnostic_honda_legacy_reply':
        return honda_legacy.inspect(root, **arguments)
    if name == 'diagnostic_honda_signals':
        return honda_suite.search(root, **arguments)
    if name == 'diagnostic_honda_signal':
        return honda_suite.inspect(root, **arguments)
    if name == "diagnostic_plan_metric":
        return plan_metrics.inspect(root, **arguments)
    if name == "diagnostic_elm_parameters":
        return elm_parameters.inspect(root, **arguments)
    if name == "diagnostic_decode_emission_faults":
        return emission_faults.decode_input(root, **arguments)
    if name == "diagnostic_coverage_card":
        return coverage_cards.query(root, **arguments)
    if name == "diagnostic_core_metric":
        return standard_core.inspect(root, **arguments)
    if name == "diagnostic_xgauge":
        return xgauge.inspect(root, **arguments)
    if name == "diagnostic_toyota_hybrid":
        return toyota_hybrid.inspect(root, **arguments)
    if name == "diagnostic_gm_can_monitor":
        return gm_can_monitors.inspect(root, **arguments)
    if name == "diagnostic_gm_parameter_documents":
        return gm_parameters.lookup(root, **arguments)
    if name == "diagnostic_gm_maf_samples":
        return gm_parameters.assess_maf(root, **arguments)
    if name == "diagnostic_decode_legacy_monitor":
        return legacy_mode06.decode_input(**arguments)
    if name == "diagnostic_gm_class2_monitor":
        return gm_monitors.inspect(root, **arguments)
    if name == "diagnostic_decode_kw1281":
        return kw1281.decode_block(root, **arguments)
    if name == "diagnostic_reader_profile_decode":
        return logger_profiles.decode_reply(root, **arguments)
    if name == "diagnostic_readiness":
        return readiness.query(root, **arguments)
    if name == "diagnostic_match_nissan_ecm_part":
        return nissan_ecm.match(root, **arguments)
    if name == "diagnostic_decode_standard_obd":
        return standard_obd.decode_input(**arguments)
    if name == "diagnostic_capture_standard_profile":
        return standard_obd.retained_profile(data_root, capture_owner, **arguments)
    if name == "diagnostic_capture_decode_metric":
        return capture_metrics.derive(data_root, capture_owner, catalog_root=root, **arguments)
    if name == "diagnostic_capture_measurements":
        return capture_metrics.search(data_root, capture_owner, catalog_root=root, **arguments)
    if name == "diagnostic_capture_search":
        return captures.search(data_root, capture_owner, **arguments)
    if name == "diagnostic_capture_event":
        return captures.inspect(data_root, capture_owner, **arguments)
    if name == "diagnostic_match_toyota_calibration":
        return toyota_calibrations.match(root, **arguments)
    if name == "diagnostic_decode_can_calibration":
        return calibration_info.decode_input(**arguments)
    if name == "diagnostic_calibration_candidates":
        return subaru_calibrations.candidates(root, **arguments)
    if name == "diagnostic_status":
        value = json.loads((root / "coverage.json").read_text())
        value.pop("scope", None)
        value["reference_summary"] = json.loads((root / "reference-summary.json").read_text())["counts"] if (root / "reference-summary.json").exists() else {}
        value["fixture_replay"] = json.loads((root / "fixture-audit.json").read_text())["counts"] if (root / "fixture-audit.json").exists() else {}
        value["read_plan_summary"] = json.loads((root / "read-plan-summary.json").read_text())["counts"] if (root / "read-plan-summary.json").exists() else {}
        value["live_vehicle_connection"] = False
        return value
    if name == "diagnostic_sources":
        values = json.loads((catalog.PACKAGE / "sources.json").read_text())["sources"]
        if (root / "source-registry.json").exists():
            values += json.loads((root / "source-registry.json").read_text())
        words = arguments.get("query", "").lower().split()
        return [v for v in values if all(word in json.dumps(v).lower() for word in words)]
    if name == "diagnostic_search":
        return catalog.search(root, **arguments)
    if name == "diagnostic_reference_search":
        return references.search(root, **arguments)
    if name == "diagnostic_year_evidence":
        return fixtures.query(root, **arguments)
    if name == "diagnostic_read_plans":
        return plans.search(root, **arguments)
    if name == "diagnostic_vehicle_context":
        return applicability.context(root, **arguments)
    if name == "diagnostic_ecu_identity":
        return identity.match(root, **arguments)
    if name == "diagnostic_decode_signal":
        return decode.decode_signal(**arguments)
    if name == "diagnostic_decode_dtcs":
        return decode.decode_dtc_bytes(**arguments)
    if name == "diagnostic_decode_elm":
        return elm.parse_response(**arguments)
    if name == "diagnostic_ssm_profile":
        return ssm.profile(root, **arguments)
    if name == "diagnostic_ssm_decode":
        return ssm.decode_recorded(root, **arguments)
    if name == "diagnostic_gm_pid":
        return gm.inspect(root, **arguments)
    if name == "diagnostic_decode_gm_pid_elm":
        return gm.decode_elm_capture(root, **arguments)
    if name == "diagnostic_gm_controller":
        return gm_identity.inspect(root, **arguments)
    if name == "diagnostic_decode_gm_elm":
        return gm_identity.decode_elm_capture(**arguments)
    if name == "diagnostic_ford_monitor_values":
        return ford.inspect(root, **arguments)
    if name == "diagnostic_decode_can_monitor":
        return mode06.decode_input(root, **arguments)
    if name == "diagnostic_chrysler_ccd":
        return chrysler.decode_recorded(root, **arguments)
    if name == 'diagnostic_programming_plan':
        if (Path(root) / 'source-pack-manifest.json').is_file() and Path(data_root).resolve().is_relative_to(Path(root).resolve()):
            raise ValueError('Programming sessions require --capture-root outside the immutable public source pack')
        return programming.inspect_registered(data_root, **arguments)
    if name == "diagnostic_simos_firmware":
        return firmware.inspect_artifact(root, **arguments)
    if name == "diagnostic_supported_pids":
        return decode.supported_pids(**arguments)
    if name == "diagnostic_battery_summary":
        return analysis.battery_summary(**arguments)
    if name == "diagnostic_energy_summary":
        return analysis.energy_summary(**arguments)
    if name == "diagnostic_compare_dtcs":
        return analysis.compare_dtcs(**arguments)
    if name == "diagnostic_feature_inventory":
        return json.loads((catalog.PACKAGE / "features.json").read_text())
    return vehicle_info.lookup(**arguments)


def serve(root, online=False, capture_owner=None, capture_root=None):
    if capture_owner is not None:
        captures.owner_key(capture_owner)
    initialized = ready = False
    while line := sys.stdin.buffer.readline(LIMIT + 1):
        if len(line) > LIMIT:
            print("Diagnostic MCP input exceeds size limit", file=sys.stderr)
            return
        request = None
        response_id = None
        try:
            request = json.loads(line)
            if not isinstance(request, dict) or request.get("jsonrpc") != "2.0" or not isinstance(request.get("method"), str):
                raise ValueError("Invalid JSON-RPC request")
            if "id" not in request:
                if request["method"] == "notifications/initialized" and initialized:
                    ready = True
                continue
            if request["id"] is not None and type(request["id"]) not in (int, str):
                raise ValueError("Invalid request ID")
            response_id = request["id"]
            params = request.get("params", {})
            if not isinstance(params, dict):
                raise ValueError("Expected object parameters")
            method = request["method"]
            if method == "initialize" and not initialized:
                version = params.get("protocolVersion")
                result = {"protocolVersion": version if version in PROTOCOLS else "2025-11-25", "capabilities": {"tools": {}},
                          "serverInfo": {"name": "garageaid-diagnostics", "version": "0.2.0"},
                          "instructions": "Source definitions and supplied observations only. No live vehicle, coding or programming executor. Do not claim source-present counts are verified coverage."}
                initialized = True
            elif method == "ping":
                result = {}
            elif not ready:
                raise ValueError("Initialize the MCP session first")
            elif method == "tools/list":
                result = {"tools": TOOLS + (ONLINE if online else []) + (CAPTURE_TOOLS if capture_owner is not None else [])}
            elif method == "tools/call":
                try:
                    value = call(params.get("name"), params.get("arguments", {}), root, online, capture_owner, capture_root)
                    result = {"content": [{"type": "text", "text": json.dumps(value, ensure_ascii=False, allow_nan=False)}], "isError": False}
                except (ValueError, TypeError, KeyError, OSError, sqlite3.Error, OverflowError) as error:
                    result = {"content": [{"type": "text", "text": str(error)}], "isError": True}
            else:
                print(json.dumps({"jsonrpc": "2.0", "id": request["id"], "error": {"code": -32601, "message": "Method not found"}}), flush=True)
                continue
            response = {"jsonrpc": "2.0", "id": request["id"], "result": result}
        except (ValueError, TypeError, KeyError, RecursionError) as error:
            response = {"jsonrpc": "2.0", "id": response_id,
                        "error": {"code": -32700 if isinstance(error, json.JSONDecodeError) else -32600, "message": str(error)}}
        print(json.dumps(response, ensure_ascii=False, allow_nan=False), flush=True)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--root", type=Path, default=catalog.DEFAULT_ROOT)
    parser.add_argument("--enable-online", action="store_true")
    parser.add_argument("--capture-owner", type=captures.owner_key, help="Enable capture lookup for exactly local or one backend owner UUID")
    parser.add_argument("--capture-root", type=Path, help="Private captures/results/programming-sessions directory, separate from the shared --root catalog")
    args = parser.parse_args()
    serve(args.root, args.enable_online, args.capture_owner, args.capture_root)
