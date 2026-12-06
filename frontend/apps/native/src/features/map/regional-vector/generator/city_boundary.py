"""Shared edge image repairs, confined to the actual adjoining panel halo.

The accepted base file is never edited. Its interior and the finer focus stay
protected; only an explicitly painted edge repair can blend across the join.
"""
import math
from painted_regions import rectangle,checked_file


def protected_boundary_repairs(root,manifest,protected):
    candidates=manifest.get('boundaryRepairs',[])
    if not candidates:return []
    if manifest.get('region')!='seoul-city' or len(protected)!=2:raise ValueError('boundary-protected-source')
    base=rectangle(protected[0]['mercatorBounds']);focus=rectangle(protected[1]['mercatorBounds'])
    panels={p['file']:p for p in manifest['panels']};result=[]
    sides={'north':('y',3,1,3,True),'south':('y',1,3,1,False),
           'east':('x',2,0,2,True),'west':('x',0,2,0,False)}
    for repair in candidates:
        for field in ('guide','prompt'):checked_file(root,repair[field])
        checked_file(root,repair)
        panel=panels.get(repair.get('neighborPanel'));side=sides.get(repair.get('protectedEdge'))
        if panel is None or side is None:raise ValueError('boundary-neighbor')
        axis,base_edge,near,far,positive=side;line=base[base_edge]
        core=rectangle(panel['coreBounds']);full=rectangle(panel['mercatorBounds']);bounds=rectangle(repair['mercatorBounds'])
        if abs(core[near]-line)>1e-6:raise ValueError('boundary-not-adjacent')
        halo=abs(full[near]-core[near])
        if halo<=0:raise ValueError('boundary-no-shared-halo')
        low,high=(0,2) if axis=='x' else (1,3)
        if not bounds[low]<line<bounds[high]:raise ValueError('boundary-not-crossing')
        for entry in (panel,repair):
            if len(entry['size'])!=2 or any(type(n)!=int or n<=0 for n in entry['size']):raise ValueError('boundary-size')
        original_pitch=max((full[2]-full[0])/panel['size'][0],(full[3]-full[1])/panel['size'][1])
        repair_pitch=max((bounds[2]-bounds[0])/repair['size'][0],(bounds[3]-bounds[1])/repair['size'][1])
        if repair_pitch>original_pitch+1e-9:raise ValueError('boundary-lower-density')
        outward=abs(core[far]-line)
        negative=min(line-bounds[low],halo if positive else outward)
        pos=min(bounds[high]-line,outward if positive else halo)
        along=(1,3) if axis=='x' else (0,2)
        span=[max(bounds[along[0]],core[along[0]],base[along[0]]),min(bounds[along[1]],core[along[1]],base[along[1]])]
        if span[0]>=span[1]:raise ValueError('boundary-empty-span')
        clip=[line-negative,span[0],line+pos,span[1]] if axis=='x' else [span[0],line-negative,span[1],line+pos]
        if clip[0]<focus[2] and clip[2]>focus[0] and clip[1]<focus[3] and clip[3]>focus[1]:raise ValueError('boundary-focus-intersection')
        result.append({**repair,'coreBounds':clip,'boundaryBlend':{'axis':axis,'line':line,'negative':negative,'positive':pos,'span':span,'endFade':min(halo,(span[1]-span[0])/4)}})
    return result
