"""Synthetic Service02 join counterexamples; never physical vehicle evidence."""
from copy import deepcopy
from . import standard_core


def event(request, payload=None, ecu='7E8', protocol=6, text=None):
    if text is None:
        if protocol < 6:
            text = '486B10' + payload + '00\r'
        else:
            header = ecu if protocol in (6, 8) else '18DAF110'
            text = header + f'{len(bytes.fromhex(payload)):02X}' + payload + '\r'
    return dict(observed_at='2026-12-07T12:00:00Z', request=request, protocol=protocol, text=text)


def cases():
    result = []
    def add(name, events, status, index=None):
        result.append(dict(name=name, events=events, event_index=len(events)-1 if index is None else index,
                           expected_status=status))
    cause = event('020200', '4202000130')
    bitmap = event('020000', '420000FFFFFFFF')
    metric = event('020C00', '420C001AF8')
    valid = [cause, bitmap, metric]
    add('stored_supported_RPM', valid, 'decoded_source_candidate')
    for row in standard_core.REVIEW['metrics']:
        pid = row['id'][2:]
        raw = (1 << (row['byte_width']*8))//2
        quantity = event('02'+pid+'00', '42'+pid+'00'+raw.to_bytes(row['byte_width'], 'big').hex())
        chain = [event('020000','420000FFFFFFFF')]
        if int(pid,16) > 32: chain.append(event('022000','422000FFFFFFFF'))
        if int(pid,16) > 64: chain.append(event('024000','424000FFFFFFFF'))
        add('formula_'+pid, [cause,*chain,quantity], 'decoded_source_candidate')
    for pid,data in [('0C','FFFF'),('0D','FF'),('2F','00')]:
        chain = [bitmap] + ([event('022000','422000FFFFFFFF')] if int(pid,16)>32 else [])
        add('source_null_'+pid,[cause,*chain,event('02'+pid+'00','42'+pid+'00'+data)],'source_null')
    for protocol in range(1,10):
        add('protocol_'+str(protocol),[event('020200','4202000130',protocol=protocol),
            event('020000','420000FFFFFFFF',protocol=protocol),
            event('020C00','420C001AF8',protocol=protocol)],'decoded_source_candidate')
    add('absent_frame',[event('020200','4202000000'),bitmap,metric],'frame_reported_not_stored')
    add('missing_cause',[bitmap,metric],'cause_not_established')
    add('future_cause',[bitmap,metric,cause],'cause_not_established',1)
    add('other_ECU_cause',[event('020200','4202000130',ecu='7E9'),bitmap,metric],'cause_not_established')
    add('other_protocol_cause',[event('020200','4202000130',protocol=8),bitmap,metric],'cause_not_established')
    add('other_frame_cause',[event('020201','4202010130'),bitmap,metric],'cause_not_established')
    add('bad_cause_echo',[event('020200','4202010130'),bitmap,metric],'cause_not_established')
    add('malformed_cause',[event('020200','42020001'),bitmap,metric],'cause_not_established')
    add('pending_cause',[event('020200','7F0278'),bitmap,metric],'cause_not_established')
    add('no_data_cause',[event('020200',text='NO DATA\r'),bitmap,metric],'cause_not_established')
    add('duplicate_cause_attempts',[cause,cause,bitmap,metric],'cause_not_established')
    add('duplicate_cause_replies',[event('020200',text=cause['text']*2),bitmap,metric],'cause_not_established')
    add('no_support',[cause,metric],'support_not_established')
    add('future_support',[cause,metric,bitmap],'support_not_established',1)
    add('other_ECU_support',[cause,event('020000','420000FFFFFFFF',ecu='7E9'),metric],'support_not_established')
    add('other_protocol_support',[cause,event('020000','420000FFFFFFFF',protocol=8),metric],'support_not_established')
    add('other_frame_support',[cause,event('020001','420001FFFFFFFF'),metric],'support_not_established')
    add('current_data_support',[cause,event('0100',text='7E8 06 41 00 FF FF FF FF\r'),metric],'support_not_established')
    add('not_advertised',[cause,event('020000','42000000000000'),metric],'support_not_established')
    add('malformed_support',[cause,event('020000','420000FF'),metric],'support_not_established')
    add('pending_support',[cause,event('020000','7F0278'),metric],'support_not_established')
    add('duplicate_support',[cause,bitmap,bitmap,metric],'support_not_established')
    add('duplicate_support_replies',[cause,event('020000',text=bitmap['text']*2),metric],'support_not_established')
    add('incomplete_support',[cause,event('020000',text=bitmap['text']+'7E8 10 08 42 00 00 FF FF FF\r'),metric],'support_not_established')
    add('support_chain_out_of_order',[cause,event('022000','422000FFFFFFFF'),bitmap,event('022F00','422F0080')],'support_not_established')
    add('support_chain_stops',[cause,event('020000','420000FFFFFFFE'),event('022F00','422F0080')],'support_not_established')
    add('support_chain_missing_middle',[cause,bitmap,event('024000','424000FFFFFFFF'),event('024200','42420036B0')],'support_not_established')
    add('quantity_wrong_frame',[cause,bitmap,event('020C00','420C011AF8')],'freeze_decode_error')
    add('quantity_truncated',[cause,bitmap,event('020C00','420C001A')],'freeze_decode_error')
    add('quantity_excess',[cause,bitmap,event('020C00','420C001AF800')],'freeze_decode_error')
    add('incomplete_quantity',[cause,bitmap,event('020C00',text=metric['text']+'7E8 10 08 42 0C 00 1A F8 00\r')],'incomplete_same_address_stream')
    add('quantity_pending',[cause,bitmap,event('020C00','7F0278')],'response_pending')
    add('quantity_negative',[cause,bitmap,event('020C00','7F0231')],'negative_response')
    add('quantity_malformed_negative',[cause,bitmap,event('020C00','7F027800')],'freeze_decode_error')
    add('additional_manufacturer_frame',[cause,bitmap,event('020C01','420C011AF8')],'manufacturer_additional_frame_layout_not_reviewed')
    add('unreviewed_PID',[cause,bitmap,event('02FF00','42FF0080')],'PID_formula_outside_selected_review')
    add('cause_only',[cause],'cause_DTC_only')
    add('terminal_bitmap_reserved_bit',[event('02E000','42E00000000001')],'Service02_bitmap_only_not_Service01_support')
    add('duplicate_quantity',[cause,bitmap,event('020C00',text=metric['text']*2)],'multiple_same_address_replies_no_selection')
    add('mixed_ECUs',[event('020200',text=cause['text']+cause['text'].replace('7E8','7E9').replace('0130','0000')),
                      event('020000',text=bitmap['text']+bitmap['text'].replace('7E8','7E9')),
                      event('020C00',text=metric['text']+metric['text'].replace('7E8','7E9'))],'decoded_source_candidate')
    return deepcopy(result)
