import json,pathlib
P=pathlib.Path
g=P('tools/windows/guest')
a=json.loads(P('dist/freedoom/main.fcl').read_text().splitlines()[23].split('"')[1])
with open('map.txt','w') as f:
 print(len(a[2]),file=f)
 for lo,hi,_,edges in a[2]:
  print(hi-lo,len(edges),file=f)
  for e in edges:print(*e,file=f)
P('items.txt').write_text('\n'.join(' '.join(map(str,t)) for t in [[-310,256,2],[-277,319,2]]+a[1]))
for path,needle,replacement in [('fcl/FclExpressionEvaluator','Object value = FclVolatileFunction.call','Bot.observe(arguments); Object value = FclVolatileFunction.call'),('app/PixelSurface','try{current=decode(data);','com.follarce.fcl.Bot.frame(data); try{current=decode(data);')]:
 p=P('src/main/java/com/follarce/'+path+'.java')
 s=p.read_text(); assert needle in s
 P(p.name).write_text(s.replace(needle,replacement))
