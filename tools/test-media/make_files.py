#!/usr/bin/env python3
"""Makes test files for the Files app on the emulator: documents, PDFs, archives, audio, video,
photos, an APK, duplicates, old downloads, old screenshots, empty and hidden folders.

    python3 tools/test-media/make_files.py     # writes test-media/out/<device path>/...
    tools/test-media/seed-emulator.sh          # pushes them to the emulator

Photos and videos are borrowed from Gallery's generated test media when it exists
(~/Project/Personal/gallery-android/test-media/out). Audio uses macOS `say` + `afconvert`.
Output is gitignored. No real people, no real documents.
"""
import io
import os
import shutil
import subprocess
import tarfile
import time
import zipfile
from datetime import datetime

ROOT = os.path.join(os.path.dirname(__file__), '..', '..', 'test-media', 'out')
GALLERY = os.path.expanduser('~/Project/Personal/gallery-android/test-media/out')
WEATHER_DIST = os.path.expanduser('~/Project/Personal/weather-android/dist')


def path(*p):
    full = os.path.join(ROOT, *p)
    os.makedirs(os.path.dirname(full), exist_ok=True)
    return full


def stamp(p, when):
    t = time.mktime(datetime.strptime(when, '%Y-%m-%d %H:%M').timetuple())
    os.utime(p, (t, t))


def pdf(p, pages, when):
    """A tiny valid PDF with Helvetica text, one list of lines per page."""
    objs = []
    page_ids = []
    font_id = 3
    objs.append(None)  # 1 catalog
    objs.append(None)  # 2 pages
    objs.append(b"<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica >>")
    for lines in pages:
        y = 760
        ops = ["BT /F1 22 Tf 56 %d Td (%s) Tj ET" % (y, esc(lines[0]))]
        for line in lines[1:]:
            y -= 26
            ops.append("BT /F1 13 Tf 56 %d Td (%s) Tj ET" % (y, esc(line)))
        stream = "\n".join(ops).encode('latin-1')
        objs.append(b"<< /Length %d >>\nstream\n" % len(stream) + stream + b"\nendstream")
        content_id = len(objs)
        objs.append(("<< /Type /Page /Parent 2 0 R /MediaBox [0 0 595 842] /Resources << /Font << /F1 %d 0 R >> >> /Contents %d 0 R >>" % (font_id, content_id)).encode())
        page_ids.append(len(objs))
    objs[0] = b"<< /Type /Catalog /Pages 2 0 R >>"
    objs[1] = ("<< /Type /Pages /Kids [%s] /Count %d >>" % (" ".join("%d 0 R" % i for i in page_ids), len(page_ids))).encode()
    out = io.BytesIO()
    out.write(b"%PDF-1.4\n")
    offsets = []
    for i, o in enumerate(objs, 1):
        offsets.append(out.tell())
        out.write(b"%d 0 obj\n" % i + o + b"\nendobj\n")
    xref = out.tell()
    out.write(b"xref\n0 %d\n0000000000 65535 f \n" % (len(objs) + 1))
    for off in offsets:
        out.write(b"%010d 00000 n \n" % off)
    out.write(b"trailer\n<< /Size %d /Root 1 0 R >>\nstartxref\n%d\n%%%%EOF\n" % (len(objs) + 1, xref))
    with open(path(p), 'wb') as f:
        f.write(out.getvalue())
    stamp(path(p), when)


def esc(s):
    return s.replace('\\', '\\\\').replace('(', '\\(').replace(')', '\\)')


def text(p, body, when):
    with open(path(p), 'w') as f:
        f.write(body)
    stamp(path(p), when)


def office(p, member, xml_body, when):
    """Minimal docx/xlsx/pptx: enough XML for text search; other apps may not open them."""
    with zipfile.ZipFile(path(p), 'w', zipfile.ZIP_DEFLATED) as z:
        z.writestr('[Content_Types].xml', '<?xml version="1.0"?><Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types"/>')
        z.writestr(member, xml_body)
    stamp(path(p), when)


def say(p, words, when):
    aiff = path(p) + '.aiff'
    subprocess.run(['say', '-o', aiff, words], check=True)
    subprocess.run(['afconvert', '-f', 'm4af', '-d', 'aac', aiff, path(p)], check=True)
    os.remove(aiff)
    stamp(path(p), when)


def copy(src, dst, when=None):
    if not os.path.exists(src):
        return False
    shutil.copy2(src, path(dst))
    if when:
        stamp(path(dst), when)
    return True


def main():
    if os.path.exists(ROOT):
        shutil.rmtree(ROOT)

    # Documents
    pdf('Download/Boarding pass CGK-DPS.pdf', [
        ['BOARDING PASS', 'CGK  Jakarta  ->  DPS  Denpasar', 'Flight 0412   Date 2 Dec   Boards 06:15', 'Gate B4   Seat 23A   Group 3', 'Passenger: TEST PASSENGER'],
        ['Before you fly', 'Be at the gate 20 minutes before boarding.', 'Cabin bag: one piece, 7 kg.'],
    ], '2026-11-30 08:10')
    pdf('Download/Invoice NOV-2026.pdf', [['INVOICE NOV-2026', 'Internet, November 2026', 'Total due: IDR 385,000', 'Pay before 10 December.']], '2026-11-20 09:00')
    pdf('Documents/Car/Car insurance 2026.pdf', [['Car insurance 2026', 'Policy TEST-0001', 'To claim, send the invoice with the claim form to the insurer.']], '2026-04-18 10:00')
    copy(path('Documents/Car/Car insurance 2026.pdf'), 'Download/Car insurance 2026.pdf', '2026-04-18 10:00')  # duplicate
    pdf('Download/Old/Passport renewal form.pdf', [['Passport renewal form', 'Fill in all fields in block capitals.']], '2026-03-02 14:00')
    text('Documents/router-notes.txt', """# Home network
Router admin page: 192.168.1.1
Wi-Fi: HomeNet-5G (password is in the Vault)
NAS: 192.168.1.10, share "media"
Raspberry Pi: pi.local, SSH on port 22

## ISP
Support line: [ISP PHONE]
ISP says the invoice number is on the back of the modem.
Speed test 28 Nov: 96 down / 48 up

## To do
- give the NAS a fixed address in the router
- update the Pi before the long weekend
- check the UPS battery date
""", '2026-11-24 21:00')
    text('Documents/Rendang recipe.txt', "Rendang\n\n1 kg beef, coconut milk, lemongrass, galangal, chillies.\nCook slowly for 3 hours until dry.\n", '2026-11-02 18:00')
    text('Documents/notes.md', "# Notes\n\n- Renew the domain in January\n- Back up the NAS photos to the USB drive\n", '2026-10-11 07:30')
    text('Documents/.hidden-notes.txt', "This file starts with a dot, so Files hides it unless Show hidden files is on.\n", '2026-09-01 12:00')
    office('Documents/Tenancy agreement 2026.docx', 'word/document.xml',
           '<w:document><w:body><w:p><w:r><w:t>Tenancy agreement 2026. The rent invoice is sent on the first of each month.</w:t></w:r></w:p></w:body></w:document>', '2026-11-12 10:00')
    office('Download/Budget 2027.xlsx', 'xl/sharedStrings.xml', '<sst><si><t>Budget 2027</t></si><si><t>Groceries</t></si><si><t>Internet invoice</t></si></sst>', '2026-11-27 20:00')
    office('Documents/Work/Q4 review.pptx', 'ppt/slides/slide1.xml', '<p:sld><a:t>Q4 review</a:t><a:t>Numbers are up</a:t></p:sld>', '2026-11-06 16:00')
    text('Documents/Work/meeting.csv', "date,topic\n2026-11-06,Q4 review\n", '2026-11-06 16:30')

    # Archives
    with zipfile.ZipFile(path('Download/Bali trip photos.zip'), 'w', zipfile.ZIP_DEFLATED) as z:
        cam = os.path.join(GALLERY, 'DCIM', 'Camera')
        jpgs = sorted(f for f in os.listdir(cam) if f.endswith('.jpg'))[:9] if os.path.isdir(cam) else []
        for i, f in enumerate(jpgs):
            z.write(os.path.join(cam, f), 'Day %d/%s' % (i // 3 + 1, f))
        z.write(path('Download/Boarding pass CGK-DPS.pdf'), 'Itinerary.pdf')
        z.writestr('README.txt', 'Photos from the Bali trip, three days.\n')
        inner = io.BytesIO()
        with zipfile.ZipFile(inner, 'w') as iz:
            iz.writestr('receipt-1.txt', 'Dinner 450,000\n')
            iz.writestr('receipt-2.txt', 'Boat 1,200,000\n')
        z.writestr('Receipts.zip', inner.getvalue())
    stamp(path('Download/Bali trip photos.zip'), '2026-11-29 22:00')
    with tarfile.open(path('Documents/Backup/notes-backup.tar.gz'), 'w:gz') as t:
        t.add(path('Documents/router-notes.txt'), 'notes/router-notes.txt')
        t.add(path('Documents/notes.md'), 'notes/notes.md')
    stamp(path('Documents/Backup/notes-backup.tar.gz'), '2026-10-01 09:00')
    # A password-protected zip (ZipCrypto; password "test1234") to check the password prompt.
    pw = path('Download/Locked notes.zip')
    subprocess.run(['zip', '-q', '-j', '-P', 'test1234', pw, path('Documents/notes.md')], check=True)
    stamp(pw, '2026-11-15 11:00')

    # Audio
    say('Music/Morning note.m4a', 'Good morning. This is a test recording for the Files app audio player.', '2026-11-25 07:00')
    say('Music/Podcasts/Episode 12.m4a', 'Episode twelve. Today we talk about backing up your photos to a home server.', '2026-11-18 19:00')
    say('Recordings/Voice memo 1124.m4a', 'Remember to bring the USB drive to the office.', '2026-11-24 12:00')

    # Video + subtitles
    vid = os.path.join(GALLERY, 'DCIM', 'Camera', 'VID_20261129_171500.mp4')
    if copy(vid, 'Movies/Family/Birthday clip.mp4', '2026-11-29 17:15'):
        text('Movies/Family/Birthday clip.srt', "1\n00:00:00,500 --> 00:00:03,000\nHappy birthday!\n\n2\n00:00:03,200 --> 00:00:06,000\nMake a wish.\n", '2026-11-29 17:20')
        copy(vid, 'Download/Birthday clip (copy).mp4', '2026-11-29 18:00')  # duplicate
    copy(os.path.join(GALLERY, 'DCIM', 'Camera', 'VID_20251129_160000.mp4'), 'Movies/Beach.mp4', '2025-11-29 16:00')

    # Photos
    cam = os.path.join(GALLERY, 'DCIM', 'Camera')
    if os.path.isdir(cam):
        jpgs = sorted(f for f in os.listdir(cam) if f.endswith('.jpg'))
        for f in jpgs[-8:]:
            copy(os.path.join(cam, f), 'Pictures/Bali/' + f)
        copy(os.path.join(cam, jpgs[-1]), 'Download/' + jpgs[-1])  # duplicate
    shots = os.path.join(GALLERY, 'Pictures', 'Screenshots')
    if os.path.isdir(shots):
        for i, f in enumerate(sorted(os.listdir(shots))[:4]):
            copy(os.path.join(shots, f), 'Pictures/Screenshots/' + f, '2026-0%d-1%d 10:00' % (6 + i % 3, i))

    # APK: Iwan's own weather app, as a downloaded installer
    apks = sorted(f for f in os.listdir(WEATHER_DIST) if f.endswith('.apk')) if os.path.isdir(WEATHER_DIST) else []
    if apks:
        copy(os.path.join(WEATHER_DIST, apks[-1]), 'Download/' + apks[-1], '2026-11-30 07:00')

    # Old downloads (not opened for months) and empty folders
    text('Download/Old/old-router-manual.txt', 'Manual for the old router.\n', '2026-05-01 10:00')
    os.makedirs(path('Download/Empty folder/x'), exist_ok=True)
    os.rmdir(path('Download/Empty folder/x'))
    os.makedirs(path('Documents/Empty/Nested empty/x'), exist_ok=True)
    os.rmdir(path('Documents/Empty/Nested empty/x'))
    text('Documents/Hidden stuff/.nomedia', '', '2026-01-01 00:00')

    n = sum(len(fs) for _, _, fs in os.walk(ROOT))
    print('made %d files in %s' % (n, os.path.abspath(ROOT)))


if __name__ == '__main__':
    main()
