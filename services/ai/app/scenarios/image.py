"""图片预处理：把用户拍的照片压到视觉模型够用的大小，省流量和 token。损坏或不支持的图片在这里拦下。"""
from __future__ import annotations

import base64
import binascii
import io
import re

from PIL import Image, ImageOps, UnidentifiedImageError

MAX_SIDE = 1280
JPEG_QUALITY = 82
MAX_SOURCE_BYTES = 15 * 1024 * 1024

# PIL 的格式名 → MIME。输出统一转成 JPEG，输入只接受这三种
_FORMAT_MIMES = {"JPEG": "image/jpeg", "PNG": "image/png", "WEBP": "image/webp"}
_DATA_URL_RE = re.compile(r"^data:([-\w.+/]+)?;base64,", re.IGNORECASE)


def _flatten(image: Image.Image) -> Image.Image:
    """统一成 RGB：JPEG 不支持透明通道，透明部分铺白底。"""
    if image.mode in ("RGB", "L"):
        return image
    if image.mode in ("RGBA", "LA", "PA") or (image.mode == "P" and "transparency" in image.info):
        rgba = image.convert("RGBA")
        canvas = Image.new("RGB", rgba.size, (255, 255, 255))
        return Image.alpha_composite(canvas.convert("RGBA"), rgba).convert("RGB")
    return image.convert("RGB")


def prepare_image(image_base64: str, mime: str = "image/jpeg") -> tuple[str, dict]:
    """返回 (data URL, {"width", "height", "bytes"})，三项都是压缩后的尺寸和字节数。

    最长边压到 1280（只缩不放），JPEG 质量 82。图片损坏、格式不支持、解开后超过 15 MB 时抛 ValueError。
    """
    payload = image_base64 or ""
    declared = mime
    if prefix := _DATA_URL_RE.match(payload):
        # 带 data URL 前缀时以前缀里声明的类型为准
        declared = prefix.group(1) or mime
        payload = payload[prefix.end():]
    if declared not in _FORMAT_MIMES.values():
        raise ValueError(f"不支持的图片格式：{declared}")

    try:
        raw = base64.b64decode(payload, validate=False)
    except (binascii.Error, ValueError) as exc:
        raise ValueError("图片 base64 无法解码") from exc
    if not raw:
        raise ValueError("图片内容为空")
    if len(raw) > MAX_SOURCE_BYTES:
        raise ValueError(f"图片解开后超过 {MAX_SOURCE_BYTES // 1024 // 1024} MB")

    try:
        image = Image.open(io.BytesIO(raw))
        image.load()
    except (UnidentifiedImageError, Image.DecompressionBombError, OSError, ValueError) as exc:
        raise ValueError("图片已损坏或无法识别") from exc
    if image.format not in _FORMAT_MIMES:
        raise ValueError(f"不支持的图片格式：{image.format}")

    image = _flatten(ImageOps.exif_transpose(image))
    if max(image.size) > MAX_SIDE:
        image = ImageOps.contain(image, (MAX_SIDE, MAX_SIDE), method=Image.Resampling.LANCZOS)

    buffer = io.BytesIO()
    image.save(buffer, format="JPEG", quality=JPEG_QUALITY, optimize=True)
    data = buffer.getvalue()
    data_url = f"data:image/jpeg;base64,{base64.b64encode(data).decode('ascii')}"
    return data_url, {"width": image.width, "height": image.height, "bytes": len(data)}
