export type ClubFlowKind='checkout'|'order'|'pay'|'onboarding'|'help';

export interface ClubFlow {
  kind:ClubFlowKind;
  id?:string;
  assistants?:boolean;
}

export function readClubFlow(options:Record<string,string|undefined>|undefined):ClubFlow|null {
  const kind=options?.kind;
  if(kind==='onboarding'||kind==='help')return {kind};
  const id=options?.id;
  if((kind==='checkout'||kind==='order'||kind==='pay')&&id&&/^[A-Za-z0-9_-]{1,80}$/.test(id)){
    return {kind,id,...(kind==='order'&&options?.part==='assistants'?{assistants:true}:{})};
  }
  return null;
}
