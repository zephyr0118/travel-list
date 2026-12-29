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
        signature, focus, score = inspect(im)
        # Analyse a small luminance thumbnail once. Occupancy at the edges
        # must not masquerade as a strong subject through the centre.
        grey = im.convert("L").resize((144, 108), Image.Resampling.LANCZOS)
        edges = grey.filter(ImageFilter.FIND_EDGES).crop((2, 2, 142, 106))
        grid = edges.resize((12, 9), Image.Resampling.BOX).tobytes()
        middle = sum(grid[i] for i in range(108) if 3 <= i%12 <= 8 and 2 <= i//12 <= 6)
        coverage = min(1, middle*108/(30*max(1,sum(grid))))
        tone = grey.resize((9,9), Image.Resampling.BOX).tobytes()
        return signature, focus, score-round((1-coverage)*15), grid, tone


# Reviewed focal points belong to the exact original, not to a city or POI.
# Keep the tower and footbridge in a common frame, and the temple roof visible.
_FRAMING = {"e2d98096ee733dc82f4766ec5a830297c20b3dfd": [.37, .72],
            "af645b76b9e7863c34abe6c4608a60583399b908": [.65, .52],
            "fa7dccf0d0f60c5bedec03e9d05bb7785eb409a1": [.50, .19]}

# Physical source offsets, in pairs for square, landscape and panoramic.
# Never key a manual crop by a fuzzy landmark name or by image dimensions.
_CROPS = {
    "b4d1cdd9265e226dc32cc6995174f3b4e119f300": [.50,.35, .50,.22, .50,.20],
    "f3c33b26b6c6fe160f79ac3131f54d3ba8b26839": [.50,.37, .50,.17, .50,.16],
    "469d62b04bdf8c66029f15f1d97cbb47e0d23be4": [.32,.34, .38,.17, .36,.14],
    "66e4b3ca7abdcae976a3df9ce81fd19da495dc8f": [.54,.32, .48,.10, .48,.10],
    # Qinghui waterfall and pool, Senso-ji roof, Chaotian Palace axis,
    # and Skytree spire. The separate river walk photo retains its bridge.
    "0fd17496901f05e5428a68b144dc01f9711c39ba": [.50,.494, .511,.80, .511,.90],
    "0a7be2c91640b14aa68ad00f09ce7dc5a1169de4": [.45,.609, .493,.40, .493,.34],
    "795a59384e78e4e5a88186d47d1b653efcecb80b": [.47,.436, .50,.436, .491,.35],
    "9ba8a8b5d4920229eb5b1139f0ef4c7f23d2dc38": [.50,.67, .527,.10, .527,.10],
}


@lru_cache(maxsize=256)
def framing(grid, ratio, anchor):
    """Maximise retained edge mass per frame with a soft centre prior."""
    def offset(weights, visible, bias):
        if visible >= .98:
            return bias
        width = len(weights)*visible
        def keep(n):
            left = (len(weights)-width)*n/20
            area = sum(value*max(0,min(i+1,left+width)-max(i,left)) for i,value in enumerate(weights))
            return area/sum(weights) - .5*(bias-n/20)**2
        return max(range(2,19),key=keep)/20 if sum(weights) else bias
    cols = [sum(grid[i::12]) for i in range(12)]
    rows = [sum(grid[i:i+12]) for i in range(0,108,12)]
    out = []
    for frame in (1, 1.60, 2.15):
        out.extend([offset(cols, frame/ratio, anchor[0]),offset(rows, ratio/frame, anchor[1])])
    return tuple(out)


@lru_cache(maxsize=96)
def compare_thumbnails(options):
    # A single bounded local comparison for a close cover decision. No image
    # leaves the licensed cache; the caller already established the subject.
    def vote(item):
        score, grid, tone, ratio, primary = item
        middle = sum(1 for i,v in enumerate(tone) if 2<=i%9<=6 and 2<=i//9<=6 and 30<v<230)
        quadrants = [sum(grid[y*12+x] for y in range(top,top+4) for x in range(left,left+6))
                     for top in (0,5) for left in (0,6)]
        balance = min(quadrants)/max(1,max(quadrants))
        return score + middle/6 + 4*balance - 4*abs(1.65-ratio) + (6 if primary else 0)
    return max(range(len(options)),key=lambda i: vote(options[i]))


def rank(photos, cache, *, feature=False, primary=None):
    if not cache:
        return photos
    checked = []
    for photo in photos:
        try:
            path = cache / "media" / (photo["sha256"]+".jpg")
            stat = path.stat()
            signature, focus, score, grid, tone = measured(path, stat.st_mtime_ns, stat.st_size,
                photo["sha256"], photo["width"], photo["height"])
            original = photo.get("originalSha1")
            ratio = photo["width"]/photo["height"]
            reviewed = _FRAMING.get(original)
            frames = _CROPS.get(original) or (reviewed*3 if reviewed else framing(grid,ratio,tuple(focus)))
            item = dict(photo, quality=max(0,score), focus=list(frames[2:4]), cropHints=list(frames))
            checked.append((score, signature, item, (score,grid,tone,ratio,primary is not None and original==primary)))
        except (OSError, TypeError, ValueError, KeyError, SyntaxError, Image.DecompressionBombError):
            continue
    checked.sort(key=lambda x: -x[0])
    if feature and len(checked)>1 and checked[0][0]-checked[1][0] <= 6:
        options = tuple(x[3] for x in checked[:5] if checked[0][0]-x[0] <= 6)
        checked.insert(0, checked.pop(compare_thumbnails(options)))
    result, seen = [], []
    for _, sig, photo, (_,_,tone,_,_) in checked:
        def duplicate(old):
            distance = (sig ^ old[0]).bit_count()
            return distance <= 5 or distance <= 10 and sum(abs(a-b) for a,b in zip(tone,old[1])) < 10*81
        if not any(map(duplicate,seen)):
            seen.append((sig,tone))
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
