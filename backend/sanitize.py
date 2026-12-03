import sys
import subprocess
from pathlib import Path

source, target, kind = sys.argv[1:]
if kind == "photo":
    from PIL import Image, ImageOps

    Image.MAX_IMAGE_PIXELS = 45_000_000
    with Image.open(source, formats=("JPEG", "PNG", "WEBP")) as original:
        if original.width * original.height > Image.MAX_IMAGE_PIXELS:
            raise ValueError("image exceeds pixel limit")
        original.load()
        upright = ImageOps.exif_transpose(original)
        upright.thumbnail((1920, 1920))
        # A fresh image deliberately carries no embedded EXIF, XMP, thumbnail,
        # GPS coordinates, or camera identifiers from the original.
        clean = Image.new("RGB", upright.size, "white")
        if "A" in upright.getbands() or "transparency" in upright.info:
            overlay = upright.convert("RGBA")
            clean.paste(overlay, mask=overlay.getchannel("A"))
        else:
            clean.paste(upright.convert("RGB"))
        clean.save(target, "JPEG", quality=88, optimize=True)
elif kind == "video":
    from imageio_ffmpeg import get_ffmpeg_exe

    subprocess.run([
        get_ffmpeg_exe(), "-nostdin", "-v", "error", "-y", "-threads", "1",
        "-protocol_whitelist", "file", "-f", "mov", "-i", source,
        "-map", "0:v:0", "-map", "0:a:0?", "-map_metadata", "-1",
        "-map_metadata:s:v", "-1", "-map_metadata:s:a", "-1", "-map_chapters", "-1",
        "-c", "copy", "-movflags", "+faststart", target,
    ], check=True, timeout=65, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
else:
    raise ValueError("unsupported media type")

if not Path(target).stat().st_size:
    raise ValueError("empty derivative")
