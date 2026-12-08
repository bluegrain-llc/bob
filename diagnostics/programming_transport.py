"""Restricted Arduino Mega2560 STK500v2 transport; no diagnostic tool uses it.

Wire constants and erase semantics: ArduinoCore-avr pinned in programming_sources.json.
No chip erase, EEPROM programming, fuse/lock programming, or arbitrary command API.
"""
from functools import reduce
import time

FLASH = 262144
APP = 253952
WRITE_END = 245760  # Source APP_END: FLASHEND-(2*8192)+1; conservative bound
PAGE = 256
EEPROM = 4096
SIGNATURE = bytes.fromhex('1e9801')


def frame(sequence, payload):
    header = bytes((0x1b, sequence, len(payload) >> 8, len(payload) & 255, 0x0e))
    data = header + payload
    return data + bytes((reduce(int.__xor__, data, 0),))


def unframe(data, sequence):
    if len(data) < 7 or data[:2] != bytes((0x1b, sequence)) or data[4] != 0x0e:
        raise ValueError('Invalid STK500v2 header/sequence')
    if int.from_bytes(data[2:4], 'big') + 6 != len(data) or len(data) > 300:
        raise ValueError('Invalid STK500v2 length')
    if reduce(int.__xor__, data, 0):
        raise ValueError('Invalid STK500v2 checksum')
    return data[5:-1]


class Bootloader:
    def __init__(self, link):
        self.link = link
        self.sequence = 0

    def _command(self, payload, data_length=0):
        self.sequence = (self.sequence + 1) & 255
        answer = unframe(self.link.exchange(frame(self.sequence, payload)), self.sequence)
        expected = 2 if not data_length else data_length + 3
        if len(answer) != expected or answer[0] != payload[0] or answer[1] != 0 or (data_length and answer[-1] != 0):
            raise ValueError('Bootloader rejected command or returned wrong length/status')
        return answer[2:-1] if data_length else b''

    def identify(self):
        # Stock Arduino signs on as AVRISP_2; unlike data replies it has no final status.
        self.sequence = (self.sequence + 1) & 255
        answer = unframe(self.link.exchange(frame(self.sequence, b'\x01')), self.sequence)
        if answer != b'\x01\x00\x08AVRISP_2':
            raise ValueError('Unsupported bootloader sign-on')
        signature = bytes(self._command(bytes((0x1b, 0, 0x30, 0, i, 0)), 1)[0] for i in range(3))
        if signature != SIGNATURE:
            raise ValueError('Not an ATmega2560')
        # Stock Mega2560 settings; read only. Never change security/fuses.
        fuses = [self._command(bytes((0x18, 0, *request)), 1)[0]
                 for request in ((0x50, 0, 0), (0x58, 8, 0), (0x50, 8, 0))]
        lock = self._command(b'\x1a\x00\x58\x00\x00', 1)[0]
        if fuses != [0xff, 0xd8, 0xfd] or lock & 0x3f != 0x0f:
            raise ValueError('Unsupported fuse/boot protection settings')
        return {'signature': signature.hex(), 'fuses': fuses, 'lock': lock}

    def _address(self, byte_address):
        self._command(b'\x06' + (byte_address // 2).to_bytes(4, 'big'))

    def read(self, start, length, *, eeprom=False):
        maximum = EEPROM if eeprom else FLASH
        if start < 0 or length < 0 or start + length > maximum or start % 2 or length % 2:
            raise ValueError('Invalid read geometry')
        output = bytearray()
        for address in range(start, start + length, PAGE):
            size = min(PAGE, start + length - address)
            # EEPROM READ uses the loaded byte address, despite word LOAD_ADDRESS.
            self._address(address)
            output.extend(self._command(bytes((0x16 if eeprom else 0x14, size >> 8, size & 255, 0x20)), size))
        return bytes(output)

    def program_page(self, address, data):
        if address % PAGE or not 0 <= address < WRITE_END or len(data) != PAGE:
            raise ValueError('Application page only')
        self._address(address)
        self._command(b'\x13\x01\x00\xc1\x0a\x40\x4c\x20\x00\x00' + data)

    def leave(self):
        self._command(b'\x11\x01\x01')


class SerialLink:
    """Explicit local pyserial connection. Opening/reset is never an MCP action."""
    mode = 'live'

    def __init__(self, port):
        import serial
        self.port = serial.Serial(port=None, baudrate=115200, timeout=2, write_timeout=2,
                                  exclusive=True)
        self.port.port = port
        self.port.dtr = False
        self.port.open()
        # Opening may reset a stock board. Wait for the application before identity.
        time.sleep(3)

    def _read(self, size):
        data = self.port.read(size)
        if len(data) != size:
            raise TimeoutError('Serial response timeout; do not automatically retry writes')
        return data

    def application_identity(self):
        self.port.reset_input_buffer()
        self.port.write(b'Q')
        q = self._read(len(b'speeduino 202501'))
        self.port.write(b'S')
        s = self._read(len(b'Speeduino 2025.01.7'))
        return {'Q': q.decode('ascii'), 'S': s.decode('ascii')}

    def reset_bootloader(self):
        self.port.dtr = False
        time.sleep(0.1)
        self.port.reset_input_buffer()
        self.port.dtr = True
        time.sleep(0.1)

    def exchange(self, request):
        self.port.write(request)
        head = self._read(5)
        length = int.from_bytes(head[2:4], 'big')
        if length > 294:
            raise ValueError('Oversized serial reply')
        return head + self._read(length + 1)

    def close(self):
        self.port.close()


class Simulator:
    """Packet-level source model, including sequential erase cursor and lost ACKs.

    Simulates bootloader protocol/memory only, never AVR instruction execution,
    electrical brownouts, bootloader corruption, or real engine behavior.
    """
    mode = 'simulator'

    def __init__(self, application, bootloader, eeprom, identities):
        if len(application) != APP or len(bootloader) != FLASH - APP or len(eeprom) != EEPROM:
            raise ValueError('Simulator geometry')
        self.flash = bytearray(application + bootloader)
        self.eeprom = bytes(eeprom)
        self.identities = identities  # digest -> independently expected runtime identity
        self.reset_bootloader()
        self.in_bootloader = False  # Initially running the known source application.
        self.writes = []
        self.fault_page = None
        self.fault = None
        self.bad_identity = False

    def application_identity(self):
        import hashlib
        if self.bad_identity:
            return {'Q': 'wrong', 'S': 'wrong'}
        return self.identities.get(hashlib.sha256(self.flash[:APP]).hexdigest(), {'Q': 'unbootable', 'S': 'unbootable'})

    def reset_bootloader(self):
        self.address = 0
        self.erase_address = 0
        self.in_bootloader = True

    def idle_timeout(self):
        # stk500boot.c recchar_timeout jumps to0 whenever word0 is not FFFF,
        # even if a partial image is not safe to execute. No application is emulated.
        if self.flash[:2] != b'\xff\xff':
            self.in_bootloader = False

    def close(self):
        pass

    def exchange(self, request):
        if not self.in_bootloader:
            raise TimeoutError('Bootloader idle timeout entered application; reset required')
        seq = request[1]
        p = unframe(request, seq)
        cmd = p[0]
        response = bytes((cmd, 0))
        if cmd == 1:
            response += b'\x08AVRISP_2'
        elif cmd == 0x1b:
            response += bytes((SIGNATURE[p[4]], 0))
        elif cmd == 0x18:
            response += bytes(({(0x50, 0): 0xff, (0x58, 8): 0xd8, (0x50, 8): 0xfd}[tuple(p[2:4])], 0))
        elif cmd == 0x1a:
            response += b'\x0f\x00'
        elif cmd == 6:
            self.address = int.from_bytes(p[1:5], 'big') * 2
        elif cmd in (0x14, 0x16):
            size = int.from_bytes(p[1:3], 'big')
            memory = self.eeprom if cmd == 0x16 else self.flash
            response += memory[self.address:self.address + size] + b'\x00'
            self.address += size
        elif cmd == 0x13:
            page = self.address // PAGE
            if page == self.fault_page and self.fault == 'before':
                raise TimeoutError('Injected timeout before page erase')
            if self.erase_address < WRITE_END:
                self.flash[self.erase_address:self.erase_address + PAGE] = b'\xff' * PAGE
                self.erase_address += PAGE
            data = p[10:]
            if page == self.fault_page and self.fault == 'torn':
                self.flash[self.address:self.address + 128] = data[:128]
                raise TimeoutError('Injected interrupted page programming')
            # AVR flash cannot set erased zero bits back to one without erase.
            self.flash[self.address:self.address + PAGE] = bytes(a & b for a, b in zip(self.flash[self.address:self.address + PAGE], data))
            self.writes.append(page)
            self.address += PAGE
            if page == self.fault_page and self.fault == 'after':
                raise TimeoutError('Injected lost ACK after committed page')
        elif cmd == 0x11:
            self.in_bootloader = False
        else:
            raise ValueError('Simulator command outside reviewed subset')
        return frame(seq, response)
