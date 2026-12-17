import sys, glob, os, time
from PIL import Image, ImageDraw
a, b, out = int(sys.argv[1]), int(sys.argv[2]), sys.argv[3]
fs = [f for f in sorted(glob.glob('panel/*.png')) if a <= int(os.path.basename(f)[:-4]) <= b]
crops = []
for f in fs:
    try: im = Image.open(f).convert('RGB').crop((40, 90, 495, 800))
    except Exception: continue
    im = im.resize((im.width // 4, im.height // 4)); d = ImageDraw.Draw(im)
    d.rectangle((0, 0, 40, 12), fill='white'); d.text((1, 0), time.strftime('%H:%M', time.localtime(int(os.path.basename(f)[:-4]))), fill='black')
    crops.append(im)
cols = 10; w, h = crops[0].size; rows = (len(crops) + cols - 1) // cols
sheet = Image.new('RGB', (cols * w, rows * h), 'white')
for i, c in enumerate(crops): sheet.paste(c, ((i % cols) * w, (i // cols) * h))
sheet.save(out); print(len(crops))
