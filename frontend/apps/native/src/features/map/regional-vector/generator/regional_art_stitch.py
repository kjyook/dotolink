"""Join already-painted boundary edits without straight rectangular cut lines.

Offline image quilting only: the inputs are image_gen edits of a shared map
crop. This module never draws geography, roof geometry, or plant sprites.
"""
import numpy as np
from PIL import Image

def retouch(original,painting,mask):
    """Package a complete painted object; never run a seam through its roof.

    The offline ownership mask includes the object's eaves/shadow. Outside it,
    original pixels remain exact. Geography is never drawn by this operation.
    """
    if mask.mode!='L' or mask.size!=original.size:
        raise ValueError('A grayscale ownership mask must match the registered crop')
    painted=painting.convert('RGB').resize(original.size,Image.Resampling.LANCZOS)
    return Image.composite(painted,original.convert('RGB'),mask)

def path(cost):
    height,width=cost.shape
    current=cost[0].astype(np.float64)
    back=np.zeros((height,width),dtype=np.int8)
    offsets=np.arange(-2,3)
    for y in range(1,height):
        choices=[]
        for dx in offsets:
            candidate=np.full(width,np.inf)
            if dx<0:candidate[-dx:]=current[:dx]+abs(dx)*.8
            elif dx>0:candidate[:-dx]=current[dx:]+dx*.8
            else:candidate=current
            choices.append(candidate)
        choices=np.stack(choices)
        choice=choices.argmin(axis=0)
        back[y]=offsets[choice]
        current=cost[y]+choices[choice,np.arange(width)]
    out=np.empty(height,dtype=np.int32);out[-1]=current.argmin()
    for y in range(height-1,0,-1):out[y-1]=out[y]+back[y,out[y]]
    return out

def join(original,painting,axis,edge_start=False,edge_end=False):
    """Use a painted central repair, choose matching outer edges through artwork.

    The two-pixel antialias is deliberately narrow; broad blurred crossfades
    would duplicate trees and hide, rather than repair, disconnected paths.
    """
    painted=painting.convert('RGB').resize(original.size,Image.Resampling.LANCZOS)
    old=np.asarray(original.convert('RGB')).astype(np.float32)
    new=np.asarray(painted).astype(np.float32)
    if axis=='horizontal':old=old.transpose(1,0,2);new=new.transpose(1,0,2)
    h,w,_=old.shape
    delta=np.mean(np.abs(old-new),axis=2)
    # Repairs occupy the central strip. All pixels outside the outer search
    # windows remain byte-for-byte original before final master JPEG encoding.
    lo,hi=round(w*.27),round(w*.43)
    preference=np.square(np.linspace(-1,1,hi-lo))*2
    left=path(delta[:,lo:hi]+preference)+lo
    lo,hi=round(w*.57),round(w*.73)
    preference=np.square(np.linspace(-1,1,hi-lo))*2
    right=path(delta[:,lo:hi]+preference)+lo
    x=np.arange(w)[None,:]
    mask=np.minimum(np.clip((x-left[:,None])/2,0,1),np.clip((right[:,None]-x)/2,0,1))
    # Internal strip ends are subsequently repainted by perpendicular edits.
    # A short taper prevents a new rectangular cut at intermediate file edges.
    fade=min(32,h//8)
    if not edge_start:mask[:fade]*=np.linspace(0,1,fade)[:,None]
    if not edge_end:mask[-fade:]*=np.linspace(1,0,fade)[:,None]
    joined=np.clip(old*(1-mask[:,:,None])+new*mask[:,:,None],0,255).astype(np.uint8)
    if axis=='horizontal':joined=joined.transpose(1,0,2)
    return Image.fromarray(joined)
