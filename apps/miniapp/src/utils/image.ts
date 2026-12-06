/**
 * 器械识别用的照片：选图 + 上传前压缩。
 *
 * 小程序端按接口约定用 uni.chooseMedia / uni.compressImage。
 * H5 端的 uni 运行时没有这两个 API（只有 chooseImage，也没有 compressImage），
 * 所以用 chooseImage 选图、用 canvas 压缩；压缩规则和小程序端一样：长边不超过 1600 像素、JPEG、质量 80。
 */

export type PhotoSource = 'camera' | 'album'

export interface ChosenPhoto {
  /** 本地临时路径 */
  path: string
  /** 文件大小（字节）；拿不到时为 null */
  size: number | null
}

/** app-api.md「器械识别」：前端上传前先压缩，长边不超过 1600 像素 */
export const MAX_LONG_EDGE = 1600

/** 后端限制照片不超过 5 MB */
export const MAX_UPLOAD_BYTES = 5 * 1024 * 1024

const JPEG_QUALITY = 80

function isCancel(errMsg: string | undefined): boolean {
  return /cancel/i.test(errMsg || '')
}

/** 选一张照片。用户取消时 resolve(null)，其它失败才 reject */
export function choosePhoto(source: PhotoSource): Promise<ChosenPhoto | null> {
  let p: Promise<ChosenPhoto | null>
  // #ifdef MP-WEIXIN
  p = chooseWithMedia(source)
  // #endif
  // #ifndef MP-WEIXIN
  p = chooseWithImage(source)
  // #endif
  return p
}

// #ifdef MP-WEIXIN
function chooseWithMedia(source: PhotoSource): Promise<ChosenPhoto | null> {
  return new Promise((resolve, reject) => {
    uni.chooseMedia({
      count: 1,
      mediaType: ['image'],
      sourceType: [source],
      camera: 'back',
      // 一律拿原图：压到多大由下面的 compressForUpload 决定，微信自己的「压缩图」压得看不出细节
      sizeType: ['original'],
      success: (res) => {
        const file = Array.isArray(res.tempFiles) ? res.tempFiles[0] : res.tempFiles
        if (!file || !file.tempFilePath) {
          reject(new Error('没有拿到照片'))
          return
        }
        resolve({ path: file.tempFilePath, size: typeof file.size === 'number' ? file.size : null })
      },
      fail: (err) => {
        if (isCancel(err?.errMsg)) resolve(null)
        else reject(new Error(err?.errMsg || '选择照片失败'))
      },
    })
  })
}
// #endif

// #ifndef MP-WEIXIN
function chooseWithImage(source: PhotoSource): Promise<ChosenPhoto | null> {
  return new Promise((resolve, reject) => {
    uni.chooseImage({
      count: 1,
      sourceType: [source],
      sizeType: ['original'],
      success: (res) => {
        const paths = res.tempFilePaths
        const path = Array.isArray(paths) ? paths[0] : paths
        const files = res.tempFiles
        const file = Array.isArray(files) ? files[0] : files
        if (!path) {
          reject(new Error('没有拿到照片'))
          return
        }
        const size = file && typeof file.size === 'number' ? file.size : null
        resolve({ path, size })
      },
      fail: (err) => {
        if (isCancel(err?.errMsg)) resolve(null)
        else reject(new Error(err?.errMsg || '选择照片失败'))
      },
    })
  })
}
// #endif

/**
 * 上传前压缩，返回可以直接上传的本地路径。
 * 压缩失败、而原图本身就在后端限制（5 MB）之内时直接用原图，不让用户白选一次。
 */
export async function compressForUpload(photo: ChosenPhoto): Promise<string> {
  try {
    return await shrink(photo.path)
  } catch (err) {
    if (photo.size !== null && photo.size <= MAX_UPLOAD_BYTES) return photo.path
    throw new Error('照片处理失败，请换一张试试')
  }
}

function shrink(src: string): Promise<string> {
  let p: Promise<string>
  // #ifdef MP-WEIXIN
  p = compressMp(src)
  // #endif
  // #ifndef MP-WEIXIN
  p = compressH5(src)
  // #endif
  return p
}

/* ---------------- 小程序：uni.compressImage ---------------- */

// #ifdef MP-WEIXIN
function imageSize(src: string): Promise<{ width: number; height: number }> {
  return new Promise((resolve, reject) => {
    uni.getImageInfo({
      src,
      success: (info) => {
        if (info.width > 0 && info.height > 0) resolve({ width: info.width, height: info.height })
        else reject(new Error('读不出照片尺寸'))
      },
      fail: (err) => reject(new Error(err?.errMsg || '读不出照片尺寸')),
    })
  })
}

/**
 * 按原图尺寸压一次，返回压缩后的临时路径。
 * 需要缩小时只给长边那一个方向（compressedWidth 或 compressedHeight），另一个方向让微信等比缩放：
 * 两个都给的话，照片带旋转信息时可能被拉伸。这两个参数要基础库 2.26.0 起才生效，
 * 更老的版本只按质量压、尺寸不变——那时长边会超标，但文件仍在 5 MB 以内，照样能上传。
 */
function compressOnce(src: string, size: { width: number; height: number }): Promise<string> {
  return new Promise((resolve, reject) => {
    const options: UniNamespace.CompressImageOptions = { src, quality: JPEG_QUALITY }
    if (Math.max(size.width, size.height) > MAX_LONG_EDGE) {
      if (size.width >= size.height) options.compressedWidth = MAX_LONG_EDGE
      else options.compressedHeight = MAX_LONG_EDGE
    }
    uni.compressImage({
      ...options,
      success: (res) => (res.tempFilePath ? resolve(res.tempFilePath) : reject(new Error('压缩失败'))),
      fail: (err) => reject(new Error(err?.errMsg || '压缩失败')),
    })
  })
}

function compressMp(src: string): Promise<string> {
  // 压完再量一次没有意义：参数被老版本忽略的话，再压一次还是被忽略
  return imageSize(src).then((size) => compressOnce(src, size))
}
// #endif

/* ---------------- H5：canvas ---------------- */

// #ifndef MP-WEIXIN
function compressH5(src: string): Promise<string> {
  return new Promise((resolve, reject) => {
    const img = new Image()
    img.onload = () => {
      try {
        const scale = Math.min(1, MAX_LONG_EDGE / Math.max(img.naturalWidth, img.naturalHeight))
        const canvas = document.createElement('canvas')
        canvas.width = Math.max(1, Math.round(img.naturalWidth * scale))
        canvas.height = Math.max(1, Math.round(img.naturalHeight * scale))
        const ctx = canvas.getContext('2d')
        if (!ctx) throw new Error('canvas 不可用')
        // JPEG 没有透明通道：透明的地方先铺白，不然会变成黑的
        ctx.fillStyle = '#ffffff'
        ctx.fillRect(0, 0, canvas.width, canvas.height)
        ctx.drawImage(img, 0, 0, canvas.width, canvas.height)
        canvas.toBlob(
          (blob) => (blob ? resolve(URL.createObjectURL(blob)) : reject(new Error('压缩失败'))),
          'image/jpeg',
          JPEG_QUALITY / 100,
        )
      } catch (err) {
        reject(err instanceof Error ? err : new Error('压缩失败'))
      }
    }
    img.onerror = () => reject(new Error('照片读取失败'))
    img.src = src
  })
}
// #endif
