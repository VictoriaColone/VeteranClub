const MAX_SIDE = 560;
const MAX_BYTES = 40 * 1024;
const JPEG_PREFIX = 'data:image/jpeg;base64,';

export function scaledPayeeQrSize(width: number, height: number): { width: number; height: number } {
  if (!(width >= 32 && height >= 32)) {
    throw new Error('收款码图片尺寸过小，请上传清晰完整的收款二维码');
  }
  const longest = Math.max(width, height);
  if (longest <= MAX_SIDE) return { width: Math.round(width), height: Math.round(height) };
  const scale = MAX_SIDE / longest;
  return {
    width: Math.max(32, Math.round(width * scale)),
    height: Math.max(32, Math.round(height * scale)),
  };
}

export function decodedBase64Bytes(dataUrl: string): number {
  if (!dataUrl.startsWith(JPEG_PREFIX)) {
    throw new Error('当前浏览器无法生成 JPEG 收款码图片');
  }
  const body = dataUrl.slice(JPEG_PREFIX.length);
  const padding = body.endsWith('==') ? 2 : body.endsWith('=') ? 1 : 0;
  return body.length ? (body.length * 3) / 4 - padding : 0;
}

export async function encodePayeeQrFile(file: File): Promise<string> {
  if (!/^image\/(jpeg|png|webp)$/i.test(file.type)) {
    throw new Error('请选择 JPG、PNG 或 WebP 格式的收款二维码图片');
  }
  if (file.size > 12 * 1024 * 1024) {
    throw new Error('原图不能超过 12 MB，请裁剪后重试');
  }
  const url = URL.createObjectURL(file);
  try {
    const img = new Image();
    await new Promise<void>((resolve, reject) => {
      img.onload = () => resolve();
      img.onerror = () => reject(new Error('无法读取该图片，请更换清晰的收款二维码图片'));
      img.src = url;
    });
    const { width, height } = scaledPayeeQrSize(img.naturalWidth, img.naturalHeight);
    const canvas = document.createElement('canvas');
    canvas.width = width;
    canvas.height = height;
    const ctx = canvas.getContext('2d');
    if (!ctx) throw new Error('当前浏览器不支持图片压缩');
    ctx.fillStyle = '#ffffff';
    ctx.fillRect(0, 0, width, height);
    ctx.drawImage(img, 0, 0, width, height);
    for (const quality of [0.86, 0.74, 0.6, 0.46]) {
      const dataUrl = canvas.toDataURL('image/jpeg', quality);
      const size = decodedBase64Bytes(dataUrl);
      if (size >= 16 && size <= MAX_BYTES) return dataUrl;
    }
    throw new Error('收款码图片压缩后仍过大，请只截取二维码区域后重试');
  } finally {
    URL.revokeObjectURL(url);
  }
}
