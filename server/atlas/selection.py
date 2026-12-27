"""Pixel-level selection AFTER attribution and entity checks. Never infer a POI
from colour or similarity. The descriptor lives only for this candidate set."""
import io
from functools import lru_cache
from hashlib import sha256

from PIL import Image, ImageFilter, ImageOps, ImageStat


def inspect(image):
    """Return a perceptual signature, usable focal area and relative rank."""
    w, h = image.size
    if min(w, h) < 240 or w*h > 16_000_000 or not .47 <= w/h <= 2.85:
        raise ValueError("resolution")
    grey = image.convert("L").resize((240, 168), Image.Resampling.LANCZOS)
    hist = grey.histogram()
    clipped = (sum(hist[:6])+sum(hist[250:])) / sum(hist)
    edges = grey.filter(ImageFilter.FIND_EDGES).crop((2, 2, 238, 166))
    detail = ImageStat.Stat(edges).stddev[0]
    light = ImageStat.Stat(grey)
    if clipped > .50 or not 25 <= light.mean[0] <= 234 or light.stddev[0] < 17:
        raise ValueError("exposure")
    if detail < 11:
        raise ValueError("soft")
    # A black frame, a blank interior with a sharp border, or a text strip
    # should not win because of the edge response along the border.
    centre = edges.crop((24, 13, 212, 151))
    if ImageStat.Stat(centre).stddev[0] < 9:
        raise ValueError("empty_centre")
    grid = list(edges.resize((9, 7), Image.Resampling.BOX).tobytes())
    weight = sum(grid) or 1
    cx = sum(p*(i % 9+.5) for i, p in enumerate(grid))/(9*weight)
    cy = sum(p*(i//9+.5) for i, p in enumerate(grid))/(7*weight)
    focus = [round(min(.72, max(.28, v)), 3) for v in (cx, cy)]
    bits = grey.resize((10, 9)).tobytes()
    signature = sum(int(bits[i] > bits[i+1]) << i for i in range(89) if i % 10 != 9)
    usable = min(w, h*1.5)
    score = (min(32, usable/38) + min(29, detail*.85) + min(21, light.stddev[0]/2.5)
             + 16 - abs(light.mean[0]-128)/16 - clipped*47 - abs(w/h-1.5)*6)
    return signature, focus, round(max(0, min(100, score)))


@lru_cache(maxsize=160)
def measured(path, stamp, size, digest, width, height):
    if not 0 < size <= 3_000_000 or width*height > 16_000_000:
        raise ValueError("size")
    data = path.read_bytes()
    if len(data) != size or sha256(data).hexdigest() != digest:
        raise ValueError("digest")
    with Image.open(io.BytesIO(data)) as im:
        if im.format != "JPEG" or im.size != (width, height) or im.getexif().get(274, 1) != 1:
            raise ValueError("decode")
        return inspect(im)


# Reviewed focal points belong to the exact original, not to a city or POI.
# Keep the tower and footbridge in a common frame, and the temple roof visible.
_FRAMING = {"e2d98096ee733dc82f4766ec5a830297c20b3dfd": [.37, .72],
            "af645b76b9e7863c34abe6c4608a60583399b908": [.65, .52],
            "fa7dccf0d0f60c5bedec03e9d05bb7785eb409a1": [.50, .19]}


def rank(photos, cache):
    if not cache:
        return photos
    checked = []
    for photo in photos:
        try:
            path = cache / "media" / (photo["sha256"]+".jpg")
            stat = path.stat()
            signature, focus, score = measured(path, stat.st_mtime_ns, stat.st_size,
                photo["sha256"], photo["width"], photo["height"])
            reviewed = _FRAMING.get(photo.get("originalSha1"))
            checked.append((score, signature, dict(photo, quality=score, focus=reviewed or photo.get("focus") or focus)))
        except (OSError, TypeError, ValueError, KeyError, SyntaxError, Image.DecompressionBombError):
            continue
    result, seen = [], []
    for _, sig, photo in sorted(checked, key=lambda v: -v[0]):
        if not any((sig ^ old).bit_count() <= 5 for old in seen):
            seen.append(sig)
            result.append(photo)
    return result


def illustration(payload):
    """Strip EXIF, reject bad decodes, and size the private offline copy."""
    if not 8000 <= len(payload) <= 10_000_000:
        raise ValueError("size")
    with Image.open(io.BytesIO(payload)) as im:
        if (im.format not in {"PNG", "JPEG", "WEBP"} or getattr(im, "n_frames", 1) != 1 or
                im.width*im.height > 6_000_000 or im.width < 900 or im.height < 600 or
                not 1.2 <= im.width/im.height <= 1.95):
            raise ValueError("shape")
        rgb = ImageOps.exif_transpose(im).convert("RGB")
        _, focus, score = inspect(rgb)
        if score < 45:
            raise ValueError("quality")
        rgb.thumbnail((1440, 960), Image.Resampling.LANCZOS)
        for quality in (89, 80, 72):
            out = io.BytesIO()
            rgb.save(out, "JPEG", quality=quality, optimize=True)
            data = out.getvalue()
            if len(data) <= 550_000:
                return data, dict(width=rgb.width, height=rgb.height, quality=score,
                                  focus=focus, sha256=sha256(data).hexdigest())
    raise ValueError("oversize")
