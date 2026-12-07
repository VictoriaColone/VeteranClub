const side = 192;
const maxBytes = 20 * 1024;
const jpeg = 'data:image/jpeg;base64,';
export const avatarCanvasId = 'profile-avatar-crop';

function placement(width: number, height: number) {
  if (!(width > 0 && height > 0)) throw new Error('无法读取图片尺寸，请重新选择。');
  const scale = side / Math.min(width, height);
  return {x: (side - width * scale) / 2, y: (side - height * scale) / 2, w: width * scale, h: height * scale};
}

async function encode(exportJpeg: (quality: number) => string | Promise<string>) {
  for (const quality of [0.86, 0.68, 0.45, 0.27]) {
    const data = await exportJpeg(quality);
    if (!data.startsWith(jpeg)) throw new Error('设备无法生成 JPEG 头像，请重新选择。');
    const body = data.slice(jpeg.length);
    const padding = body.endsWith('==') ? 2 : body.endsWith('=') ? 1 : 0;
    if (body.length && body.length * 3 / 4 - padding <= maxBytes) return data;
  }
  throw new Error('图片压缩后仍过大，请换一张图片。');
}

// #ifdef H5
async function webAvatar(file: File) {
  if (!/^image\/(jpeg|png|webp)$/i.test(file.type)) throw new Error('请选择 JPG、PNG 或 WebP 图片。');
  const url = URL.createObjectURL(file);
  try {
    const img = new Image();
    await new Promise<void>((resolve, reject) => {
      img.onload = () => resolve();
      img.onerror = () => reject(new Error('无法读取图片，请换一张。'));
      img.src = url;
    });
    const canvas = document.createElement('canvas');
    canvas.width = canvas.height = side;
    const ctx = canvas.getContext('2d');
    if (!ctx) throw new Error('当前浏览器无法处理头像。');
    const {x, y, w, h} = placement(img.naturalWidth, img.naturalHeight);
    ctx.fillStyle = '#fff';
    ctx.fillRect(0, 0, side, side);
    ctx.drawImage(img, x, y, w, h);
    return await encode(quality => canvas.toDataURL('image/jpeg', quality));
  } finally { URL.revokeObjectURL(url); }
}
// #endif

// #ifdef MP-WEIXIN
/** Converts a WeChat-provided image path (e.g. chooseAvatar) into the same square JPEG data URL. */
export async function miniAvatar(path: string) {
  const info = await new Promise<UniNamespace.GetImageInfoSuccessData>((resolve, reject) =>
    uni.getImageInfo({src: path, success: resolve, fail: () => reject(new Error('无法读取图片，请换一张。'))}));
  const {x, y, w, h} = placement(info.width, info.height);
  const ctx = uni.createCanvasContext(avatarCanvasId);
  ctx.setFillStyle('#fff');
  ctx.fillRect(0, 0, side, side);
  ctx.drawImage(path, x, y, w, h);
  await new Promise<void>(resolve => ctx.draw(false, resolve));
  const files = uni.getFileSystemManager();
  return encode(async quality => {
    const image = await new Promise<string>((resolve, reject) => uni.canvasToTempFilePath({
      canvasId: avatarCanvasId, width: side, height: side, destWidth: side, destHeight: side,
      fileType: 'jpg', quality, success: value => resolve(value.tempFilePath),
      fail: () => reject(new Error('无法处理图片，请重新选择。')),
    }));
    try {
      const data = files.readFileSync(image, 'base64');
      if (typeof data !== 'string') throw new Error('无法读取处理后的头像。');
      return jpeg + data;
    } finally { files.unlink({filePath: image}); }
  });
}
// #endif

export async function chooseProfileAvatar(): Promise<string | null> {
  const selected = await new Promise<UniNamespace.ChooseImageSuccessCallbackResult | null>((resolve, reject) => {
    uni.chooseImage({
      count: 1, sizeType: ['compressed'], sourceType: ['album', 'camera'],
      // #ifdef H5
      extension: ['jpg', 'jpeg', 'png', 'webp'],
      // #endif
      success: resolve,
      fail: error => /cancel/i.test(error.errMsg) ? resolve(null) : reject(new Error('无法选择图片，请检查相册权限后重试。')),
    });
  });
  if (!selected) return null;
  // #ifdef H5
  const file = Array.isArray(selected.tempFiles) ? selected.tempFiles[0] : selected.tempFiles;
  if (file instanceof File) return webAvatar(file);
  // #endif
  // #ifdef MP-WEIXIN
  const path = Array.isArray(selected.tempFilePaths) ? selected.tempFilePaths[0] : selected.tempFilePaths;
  if (path) return miniAvatar(path);
  // #endif
  throw new Error('未读取到图片，请重新选择。');
}
