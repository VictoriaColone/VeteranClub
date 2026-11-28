import {createMockServer,STORAGE_KEY,type Order,type Product} from '../packages/core/src';

type Store = Parameters<typeof createMockServer>[0];

export function retainLegacyInvitation(storage:Store,orderId:string,playerId:string):Order {
  const server=createMockServer(storage),db=server.read();
  const order=db.orders.find(item=>item.id===orderId)!;
  const player=db.players.find(item=>item.id===playerId)!;
  order.productId='retired-product-'+orderId;
  order.productTitle='旧商品订单快照';
  order.preferredPlayerId=player.id;
  order.preferredPlayerName=player.name;
  storage.setItem(STORAGE_KEY,JSON.stringify(db));
  return order;
}

export function addPlatformProduct(storage:Store,baseId:string,price:number):Product {
  const db=createMockServer(storage).read();
  const base=db.products!.find(product=>product.id===baseId)!;
  const product={...base,id:'fixture-product-'+db.sequence++,price};
  db.products!.push(product);
  storage.setItem(STORAGE_KEY,JSON.stringify(db));
  return product;
}
