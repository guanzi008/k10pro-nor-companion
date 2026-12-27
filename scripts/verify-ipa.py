"""Check the actual iPhone device binary, Info.plist and bundled interface."""
import plistlib
import struct
import sys
import zipfile
from pathlib import Path

root = 'Payload/K10ProCompanion.app/'
with zipfile.ZipFile(sys.argv[1]) as ipa:
    assert ipa.testzip() is None
    info = plistlib.loads(ipa.read(root+'Info.plist'))
    assert info['CFBundleIdentifier'] == 'io.github.guanzi008.k10companion'
    assert info['CFBundleShortVersionString'] == sys.argv[2]
    assert info['CFBundleSupportedPlatforms'] == ['iPhoneOS']
    assert info['DTPlatformName'] == 'iphoneos' and info['NSBluetoothAlwaysUsageDescription']
    assert info['CFBundleIcons']['CFBundlePrimaryIcon']['CFBundleIconName'] == 'AppIcon'
    assert root+'embedded.mobileprovision' not in ipa.namelist()
    assert root+'_CodeSignature/CodeResources' not in ipa.namelist()
    exe = root+info['CFBundleExecutable']
    assert (ipa.getinfo(exe).external_attr >> 16) & 0o111
    data = ipa.read(exe)
    magic, cpu, _, kind, count = struct.unpack_from('<5I', data)
    assert (magic, cpu, kind) == (0xfeedfacf, 0x100000c, 2), 'expected arm64 executable'
    cursor = 32
    platforms = []
    for _ in range(count):
        command, length = struct.unpack_from('<II', data, cursor)
        assert length >= 8 and cursor + length <= len(data)
        if command == 0x32:  # LC_BUILD_VERSION
            platforms.append(struct.unpack_from('<I', data, cursor+8)[0])
        cursor += length
    assert platforms == [2], 'expected PLATFORM_IOS, not simulator or macOS'
    for item in ['index.html', 'app.js', 'sstv.js', 'NOTICE', 'LICENSE-APACHE', 'style.css', 'satellite.LICENSE.md', 'LICENSE']:
        content = ipa.read(root+'Site/'+item)
        assert content
        if item in ('index.html', 'style.css'):
            assert content == (Path('ios/Interface') / item).read_bytes()
        if item == 'app.js':
            assert b'k10-ble' in content and b'k10Ble' in content and b'RIFF' in content
    print('Verified', info['CFBundleIdentifier'], info['CFBundleShortVersionString'],
          'arm64, iPhoneOS', info['MinimumOSVersion'], 'Bluetooth, audio and app icon')
