/**
 * @dcloudio/types 3.4.x 的 Uni 接口里没有声明 uni.chooseMedia
 * （参数和返回值的类型是有的：UniNamespace.ChooseMediaOption / ChooseMediaSuccessCallbackResult）。
 * 小程序端选照片要用它，这里补上声明。
 */
interface Uni {
  chooseMedia(option: UniNamespace.ChooseMediaOption): void
}
