# US Montero diagnostic preparation

This is partial progress on [issue 50](https://github.com/bluegrain-llc/bob/issues/50).
The issue remains open. No exact Montero enhanced engine or transmission read
recipe is ready for automatic execution.

The repository retains all seven 2000–2006 checkpoints and twelve original EPA
rows. Their displacement, transmission and drive labels remain unchanged,
including the 2000 3.0 L/manual rows and 2003–2004/2006 rear-wheel-drive labels.
EPA labels are an inventory, not a complete production census or controller
identity. Montero Sport and foreign Pajero/Shogun applications remain separate.

The new manufacturer evidence adds ten historical controller rows from Mitsubishi
Motors North America's *1998–2014 Model PCM Software Updates*, revision November
2014, database N14081, pages 34–35. Facts include exact PCM part numbers, engine
ROMs, separately listed A/T ROMs, bulletin references and explicit Puerto Rico
exceptions. The source document digest and URL are retained. The copyrighted PDF,
OEM databases and firmware are kept outside the repository. These are historical
update targets, not a current parts catalog, ROM ordering rule or update advice.
No controller row for the 2000 Montero was established from this chart.

For example, `diagnostic_montero_identity` with year `2005`, market
`US_unspecified`, PCM part `1860A014` and engine ROM `364818` returns a historical
label match. The chart does not list a separate A/T ROM for that row. Supplying
that engine ROM as an A/T ROM returns an explicit mismatch/unlisted outcome.
The 2003 `MN132637` row requires engine `B91843` and, when supplied, A/T `B73212`;
A/T `B73308` belongs to the distinct `MN132636` four-speed source row. Matching
labels never establishes a wire identity, installed engine/transmission code,
metric compatibility or enhanced read route.

The Mitsubishi chart's MIT47295 and MB991855 adapter columns concern
**reprogramming**. They do not prove diagnostic read pins, ISO/KWP/CAN transport
or generic J2534 compatibility. This preparation performs no programming.

## Source-only MUT quantities

The retained GPL-2.0-or-later libmut snapshot is revision
`7cd3f1da9bea00652f0ee9dfd40258882a7080f7`, with original notices and license.
It supplies four scalar definitions: engine speed, battery voltage, ignition
timing and injector pulse width. Its example XML explicitly names Evo 8/9;
**no Montero fitment is established**. These formulas are separately labeled
source evidence, never Montero enhanced support or selected vehicle values.
Transmission, ABS, SRS and body definitions remain absent.

The source implementation uses an FTDI OpenPort serial cable, a custom 15625
baud rate, 8N1 settings, RTS/DTR control with 1800/500 ms delays, and five RPM
probes. It sends one request byte and reads two bytes, using byte one as the
value. It does not verify byte zero. There is no controller address in that
retained read geometry, and the source does not establish a negative-response
layout. OBD `7F` negative responses must not be invented for this raw stream.
These requirements are source implementation facts; they are not an instruction
to initialize a Montero or proof that an ELM version string provides this interface.
Montero-specific diagnostic pins, session entry, controller selection and
ISO/KWP/CAN or MUT routing remain unresolved per configuration.

`diagnostic_montero_mut_source` interprets only explicitly supplied raw source
bytes, with exact request selection and bounded length. It retains timeout,
no-data and wrong-controller-scope outcomes. It exposes the unchecked first byte
and unverified controller identity even for a numerical candidate. A reply
cannot verify its own controller; the helper withholds all selected vehicle
values. The 1024 generated scalar fixtures execute the retained upstream C
functions against local read/write stubs, covering all 256 byte values for all
four quantities. They are software fixtures, not vehicle observations. The
retained oracle harness can reproduce them:

```sh
cc -std=c99 -Wall -Wextra -Werror -I diagnostics/montero-evidence/libmut \
  diagnostics/montero-evidence/libmut/mut_log.c \
  diagnostics/montero-evidence/scalar-oracle.c -o /tmp/montero-scalar-oracle
/tmp/montero-scalar-oracle
```

Primary ScanGauge Mitsubishi/Pajero CAN definitions were inspected and excluded:
their model/market/year claims do not establish US Montero 2000–2006 support.
No Sport, newer CAN or Evo definitions are inherited by a Montero configuration.

## AI/helper access and remaining evidence

Offline MCP exposes `diagnostic_montero_configuration`,
`diagnostic_montero_identity` and `diagnostic_montero_mut_source`. Native
`diagnostics.query` can retrieve `montero_checkpoint_preparation`,
`montero_configuration_preparation` and `montero_source_read_recipe` through
`operation=references`; search for `Mitsubishi-Montero` or an exact source key.
Coverage cards link the preparation and explicitly show missing modules.
Fresh priority bundles include these reference records, retained evidence and
notices. The earlier 0.8.0 artifact is unchanged.

Standard quantities continue through the shared attributed 24-quantity plan,
`diagnostic_core_response` and native `diagnostics.phone_analysis`. One selected
ECU's support bitmap chain and matching replies are required; neither a Montero
year nor a historical PCM match implies standard PID support.

Issue 50 still requires exact engine/transmission codes and installed controller
bridges for each retained configuration, reusable Montero-qualified enhanced
engine **and transmission** signal definitions, and actual read-interface
requirements per recipe. The 2000 controller inventory is particularly incomplete.
No selected source-only MUT scalar is counted toward those missing bindings.
Positive/negative/truncated/wrong-controller physical replies can be retained
later through consented owner reports; lack of a physical car does not block
source research or preparation. Missing ABS/SRS/body access stays explicit.
