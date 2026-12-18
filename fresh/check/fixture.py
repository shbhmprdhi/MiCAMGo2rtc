"""Regenerate the silent high-contrast grid video from raw colors with ffmpeg."""
import subprocess
from pathlib import Path

def row(cells):
    return b"".join(bytes([v])*3*160 for v in cells)*90

frames=bytearray()
for f in range(25):
    cells=[204 if f>=4+i else 36 for i in range(9)]
    frames.extend(b"".join(row(cells[k:k+3]) for k in (0,3,6)))
subprocess.run(["ffmpeg","-hide_banner","-loglevel","error","-y","-f","rawvideo","-pix_fmt","rgb24","-s","480x270","-r","10","-i","pipe:0","-an","-pix_fmt","yuv420p","-c:v","libx264","-g","1","-crf","23","-movflags","+faststart",str(Path(__file__).with_name("tiles.mp4"))],check=True,input=frames)
