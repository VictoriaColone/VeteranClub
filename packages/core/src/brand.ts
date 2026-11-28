import type {Product} from './types';

export const CLUB_NAME = '君茂竞技';
export const CLUB_NAME_EN = 'Junmao Esports';
export const CLUB_WELCOME_SUBTITLE = `欢迎加入${CLUB_NAME}`;

const previousNames = ['君茂电竞', '君茂部落', '诺曼部落'];

export function currentClubName(name: string) {
  return previousNames.includes(name) ? CLUB_NAME : name;
}

export function currentWelcomeSubtitle(subtitle: string) {
  return subtitle === '欢迎加入星曜' || previousNames.some(name => subtitle === `欢迎加入${name}`)
    ? CLUB_WELCOME_SUBTITLE : subtitle;
}

export function currentClubProduct(product: Product): Product {
  if (product.sellerType !== 'club') return product;
  const sellerName = currentClubName(product.sellerName);
  const previousName = previousNames.find(name => product.title.startsWith(name + ' · '));
  const title = previousName
    ? CLUB_NAME + product.title.slice(previousName.length)
    : product.title;
  return sellerName === product.sellerName && title === product.title
    ? product
    : {...product, sellerName, title};
}
