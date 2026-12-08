"""Generated retained fault/readiness counterexamples; no vehicle evidence."""
from . import elm, emission_faults, standard_obd


def cases():
    out = []
    def add(name, request, text, protocol=6):
        event = dict(observed_at='2026-12-07T12:00:00Z', protocol=protocol, request=request, text=text)
        parsed = elm.parse_response(text, protocol, request)
        expected = []
        for message in parsed['messages']:
            observation = None
            if message['status'] != 'does_not_match_request':
                try:
                    observation = (standard_obd.decode_payload(message['payload'], 1) if request == '0101'
                                   else emission_faults.decode_dtcs(message['payload'], protocol, request))
                except ValueError:
                    pass
            expected.append(observation)
        out.append(dict(name=name, events=[event], expected=expected, parsed=parsed))
    def text(payload, protocol=6, ecu=None):
        if protocol < 6:
            return '486B10'+payload+'AA\r'
        return (ecu or ('7E8' if protocol in (6, 8) else '18DAF110'))+f'{len(bytes.fromhex(payload)):02X}'+payload+'\r'
    for protocol in range(1, 10):
        for request in ('03', '07', '0A'):
            service = f'{int(request,16)+64:02X}'
            for suffix, body in [('codes', '020130C123' if protocol>=6 else '0130C1230000'),
                                 ('empty', '00' if protocol>=6 else '000000000000')]:
                add(f'p{protocol}_{request}_{suffix}', request, text(service+body, protocol), protocol)
        for payload in ('41018307FF00','410100790303','410100000001','410100800000'):
            add(f'p{protocol}_{payload}', '0101', text(payload, protocol), protocol)
    for compression in (0,8):
        for bit in range(8):
            for support,incomplete in ((0,0),(1,0),(0,1),(1,1)):
                payload=f'410100{compression:02X}{support<<bit:02X}{incomplete<<bit:02X}'
                add(f'monitor_{compression}_{bit}_{support}_{incomplete}', '0101', text(payload))
        for bit in range(3):
            for support,incomplete in ((0,0),(1,0),(0,1),(1,1)):
                payload=f'4101FF{compression | support<<bit | incomplete<<(bit+4):02X}0000'
                add(f'base_{compression}_{bit}_{support}_{incomplete}', '0101', text(payload))
    for request,payloads in [('03',('43010130','43020130','430000','43010000','430201300130','4301C123','4301B123','43014123','7F0378','7F0311','7F037800','4700')),
                             ('07',('47010130','7F0778')),('0A',('4A010130','7F0A11')),
                             ('0101',('4101000000','41010000000000','410200000000','7F0178','7F0111'))]:
        for payload in payloads:
            add(request+'_'+payload,request,text(payload))
    add('mixed_partial_faults','03',text('43010130')+text('4300',ecu='7E9')+'7EA100843030130C123\r')
    add('mixed_partial_readiness','0101',text('41018307FF00')+text('410100790303',ecu='7E9')+'7EA100841010007FF00\r')
    add('same_address_partial','03',text('4300')+'7E8100843030130C123\r')
    add('duplicate_replies','03',text('4300')*2)
    for request in ('03','07','0A','0101'):
        add('no_data_'+request,request,'NO DATA\r')
    return out


if __name__ == '__main__':
    import json
    print(json.dumps(cases()))
