"""Run RawColorTest <ref.bin>, then this script <compiled shader dir> <ref.bin>."""
import sys
from pathlib import Path
from struct import pack, unpack_from
from array import array
from test_raw_statistics import Kernel

refs = Path(sys.argv[2]).read_bytes()
width, height = 112, 64
codes = (41, 205, 737, 1638, 2457, 3276, 4013)
raw = array('H', (codes[x//16] for y in range(height) for x in range(width))).tobytes()
k = Kernel("raw_preview", [len(raw), 2*len(raw), 160000, 4*(4096+445), 65536, 256, 256])
for index in range(7):
    k[index][:] = bytes(len(k[index]))
k[0][:] = raw
k[3][:16384] = array("f", (i/4095 for i in range(4096))).tobytes()
stable = None
for i, wp in enumerate((-1, -.5, 0, .20, .39, .60, 1)):
    offset = i*455*4
    k[3][16384:] = refs[offset:offset+445*4]
    expected = unpack_from("7f",refs,offset+445*4)
    k[0][:] = raw
    k[2][:] = bytes(len(k[2]))
    for mode,x,y in [(0,1,1),(1,1,1),(4,4,3),(2,7,4)]:
        k.run(pack('8I11fI12f',width,height,width*2,(2<<16)|32,width,height,1,(85<<16)|(mode<<8),
                   0,0,0,0,4095,100,10,-8,1,1,1,0,1,0,0,0,1,0,0,0,1,0,0,1),x,y)
    assert k[0][:] == raw
    # Compare raw histogram, exposure, clipping, preview histogram, AWB and analysis bytes.
    stats = k[2][:551*4]+k[2][553*4:]
    if stable is not None:
        assert stats == stable
    stable = stats
    actual,probe = unpack_from("2f",k[2],551*4)
    assert abs(actual-wp)<1e-5 and 0 < probe <= 1
    output = [unpack_from("4B",k[1],(32*width+16*x+8)*4) for x in range(7)]
    for pixel,ref in zip(output,expected):
        assert pixel[3]==255 and max(abs(channel-255*ref) for channel in pixel[:3]) <= 1,(pixel,wp,ref)
    print("White Point",wp,"preview", [px[0] for px in output],"JPEG",[round(255*r) for r in expected])

    patch = array("H", ((825,818,818,216)[(y%2)*2+x%2]
                         for y in range(height) for x in range(width))).tobytes()
    k[0][:] = patch
    k.run(pack('8I11fI12f',width,height,width*2,(2<<16)|32,width,height,1,(85<<16)|(2<<8),
               0,0,0,0,4095,100,10,8,1.42321,1,2.51388,0,1,0,0,0,1,0,0,0,1,0,0,1),7,4)
    warm = unpack_from("3B",k[1],(32*width+32)*4)
    jpeg = unpack_from("3f",refs,offset+452*4)
    assert warm[0]>warm[1]>warm[2]
    assert all(abs(a-255*b)<=1 for a,b in zip(warm,jpeg)), (wp,warm,jpeg)
    assert k[0][:] == patch
    print("  warm preview",warm,"JPEG",[round(255*r) for r in jpeg])

# Exercise the live contrast path for both packed RAW10 and RAW_SENSOR. Resetting
# the slider must restore the exact original output without changing the source.
k[3][16384:] = refs[2*455*4:(2*455+445)*4]
for fmt, white, code in ((32,4095,737), (37,1023,184)):
    if fmt == 32:
        source = pack("<H",code)*(width*height)
    else:
        source = bytes([code >> 2]*4 + [(code & 3)*85])*(width*height//4)
    k[0][:len(source)] = source
    k[2][:] = bytes(len(k[2]))
    values = []
    for contrast in (0., -1., -.5, .5, 1., 0.):
        k.run(pack("8I11fI12f",width,height,len(source)//height,((2<<16)|32) if fmt==32 else 37,
                   width,height,1,(85<<16)|(2<<8),0,0,0,0,white,100,10,8,1,1,1,0,
                   1,0,0,0,1,0,0,0,1,0,contrast,1),7,4)
        pixel = unpack_from("4B",k[1],(32*width+32)*4)
        linear = 0.5*(2*code/white)**(2**(0.75*contrast))
        encoded = 1.055*linear**(1/2.4)-0.055
        assert pixel[3] == 255 and max(abs(c-255*encoded) for c in pixel[:3]) <= 1, (fmt,contrast,pixel)
        assert k[0][:len(source)] == source
        values.append(pixel[0])
    assert values[0] == values[-1]
    print("Contrast sweep",fmt,values)
