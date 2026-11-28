import { cpSync, mkdirSync, readFileSync, writeFileSync } from 'node:fs';
import { createRequire } from 'node:module';
import { fileURLToPath } from 'node:url';
import { defineConfig, loadEnv } from 'vite';
import uni from '@dcloudio/vite-plugin-uni';
import { apiRequestUrl } from '../../packages/core/src/api';
const plugin = (uni as any).default || uni;
// uni's MP compiler expects component sources below src or its adjacent node_modules.
// npm workspaces hoist uni-ui three levels above src. Stage only the two used,
// pinned components inside src; never modify installed packages or duplicate Vue.
const require = createRequire(import.meta.url);
const uiSource = fileURLToPath(new URL('./lib/', new URL(require.resolve('@dcloudio/uni-ui/package.json'), 'file://')));
const uiTarget = fileURLToPath(new URL('./src/components/vendor-ui/', import.meta.url));
mkdirSync(uiTarget, { recursive: true });
for (const component of ['uni-icons', 'uni-number-box']) cpSync(`${uiSource}${component}`, `${uiTarget}${component}`, { recursive: true });
// The pinned number box renders its two controls as views and has no hover prop.
const numberBoxPath = `${uiTarget}uni-number-box/uni-number-box.vue`;
const numberBox = readFileSync(numberBoxPath, 'utf8')
  .replace('@click="_calcValue(\'minus\')"', `@click="_calcValue('minus')" :hover-class="disabled || inputValue <= min ? 'none' : 'club-pressed'" :hover-stay-time="70"`)
  .replace('@click="_calcValue(\'plus\')"', `@click="_calcValue('plus')" :hover-class="disabled || inputValue >= max ? 'none' : 'club-pressed'" :hover-stay-time="70"`);
writeFileSync(numberBoxPath, numberBox + '\n<style scoped lang="scss">\n@use "../../../styles/press-feedback";\n</style>\n');
function isHttpsApiBase(value: string) {
  try {
    const url = new URL(apiRequestUrl(value, '/v1/auth/session'));
    return url.protocol === 'https:';
  } catch {
    return false;
  }
}

export default defineConfig(({mode}) => {
  const env = loadEnv(mode, process.cwd(), '');
  const manifest = JSON.parse(readFileSync(new URL('./src/manifest.json', import.meta.url), 'utf8'));
  if (process.env.UNI_PLATFORM === 'mp-weixin') {
    const appid = process.env.WEIXIN_APPID ?? env.WEIXIN_APPID ?? manifest['mp-weixin'].appid ?? '';
    const apiMode = process.env.VITE_API_MODE ?? env.VITE_API_MODE ?? 'mock';
    const apiBase = process.env.VITE_API_BASE_URL ?? env.VITE_API_BASE_URL ?? '';
    if (appid && !/^wx[0-9a-f]{16}$/.test(appid)) {
      throw new Error('WEIXIN_APPID 必须是 wx 开头的 18 位小程序 AppID');
    }
    if (apiMode !== 'mock' && apiMode !== 'http') {
      throw new Error('微信小程序只支持 mock 或 http 模式，H5 服务器验收模式不能用于小程序');
    }
    if (apiMode === 'http' && (!appid || !isHttpsApiBase(apiBase))) {
      throw new Error('小程序 HTTP 联调需要真实 WEIXIN_APPID 和绝对 HTTPS 格式的 VITE_API_BASE_URL');
    }
    // uni reads this native config when emitting project.config.json. Account
    // configuration stays local; an empty AppID produces an explicit tourist demo.
    writeFileSync(new URL('./src/project.config.json', import.meta.url), JSON.stringify({
      appid: appid || 'touristappid', projectname: manifest.name, compileType: 'miniprogram',
      miniprogramRoot: './', setting: {urlCheck:true, es6:true, minified:true},
    }, null, 2));
  }
  return { base: process.env.UNI_H5_BASE || '/mobile/', plugins: [plugin()], resolve:{alias:{'@club-ui':uiTarget}}, optimizeDeps: {exclude: ['@stellar/core']}, server: {fs: {allow: ['../..']}} };
});
