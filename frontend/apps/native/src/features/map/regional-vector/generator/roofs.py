"""Decorative illustrated hip roofs, not observed architectural roof types.

Offline only. Geometry-derived axes and bounded block decomposition preserve
concavities/courtyards; every painted face and line is clipped to the inset.
"""
import math
from shapely.geometry import Polygon, LineString, MultiLineString, box
from shapely.affinity import rotate
from shapely.ops import unary_union
from generate import pieces, seed


def axis(polygon):
    corners=list(polygon.minimum_rotated_rectangle.exterior.coords)
    edges=list(zip(corners,corners[1:]))
    a,b=max(edges,key=lambda e:(round(math.dist(*e),5),e))
    angle=math.degrees(math.atan2(b[1]-a[1],b[0]-a[0]))
    return (angle+90)%180-90


def rectangularity(g):
    return g.area/g.envelope.area if g.envelope.area else 0


def blocks(g, depth=0):
    """At most eight blocks, splitting only when concavity improves."""
    if depth>=3 or rectangularity(g)>.91 or g.area<35: return [g]
    x0,y0,x1,y1=g.bounds
    candidates=[]
    for dimension in (0,1):
        values=sorted({round(p[dimension],3) for r in [g.exterior,*g.interiors] for p in r.coords})
        for value in values:
            low,high=(x0,x1) if dimension==0 else (y0,y1)
            if value-low<2 or high-value<2: continue
            cutters=(box(x0-1,y0-1,value,y1+1),box(value,y0-1,x1+1,y1+1)) if dimension==0 else (
                box(x0-1,y0-1,x1+1,value),box(x0-1,value,x1+1,y1+1))
            parts=[p for c in cutters for p in pieces(g.intersection(c),'Polygon') if p.area>.01]
            if len(parts)!=2 or min(p.area for p in parts)<12: continue
            score=sum(p.area*rectangularity(p) for p in parts)/g.area
            candidates.append((score,dimension,value,parts))
    if not candidates: return [g]
    best=max(candidates,key=lambda c:(round(c[0],6),-c[1],-c[2]))
    if best[0]<rectangularity(g)+.04: return [g]
    return [b for p in best[3] for b in blocks(p,depth+1)]


def tint(colour, strength):
    channels=[int(colour[i:i+2],16) for i in (1,3,5)]
    return '#'+''.join(f'{max(0,min(255,round(c*strength))):02X}' for c in channels)


def illustrated_roof(roof, osm):
    if not roof.is_valid or roof.area<20: return []
    angle=axis(roof)
    aligned=rotate(roof,-angle,origin=(0,0))
    family=['#BE815C','#B48A69','#C78C64','#A98269','#C3936D'][seed(osm)%5]
    faces=[]
    # Plane slope normals are transformed back to the fixed world light.
    light=(-math.sqrt(.5),math.sqrt(.5))
    for block in blocks(aligned):
        x0,y0,x1,y1=block.bounds
        width,height=x1-x0,y1-y0
        if min(width,height)<1: continue
        a,b,c,d=(x0,y0),(x1,y0),(x1,y1),(x0,y1)
        if width>=height:
            r0=(x0+height*.3,(y0+y1)/2)
            r1=(x1-height*.3,(y0+y1)/2)
            polygons=[([a,b,r1,r0],(0,-1)),([c,d,r0,r1],(0,1)),([d,a,r0],(-1,0)),([b,c,r1],(1,0))]
        else:
            r0=((x0+x1)/2,y0+width*.3)
            r1=((x0+x1)/2,y1-width*.3)
            polygons=[([a,b,r0],(0,-1)),([c,d,r1],(0,1)),([d,a,r0,r1],(-1,0)),([b,c,r1,r0],(1,0))]
        for vertices,normal in polygons:
            plane=Polygon(vertices)
            if plane.is_empty or plane.area<.2: continue
            theta=math.radians(angle)
            nx=normal[0]*math.cos(theta)-normal[1]*math.sin(theta)
            ny=normal[0]*math.sin(theta)+normal[1]*math.cos(theta)
            colour=tint(family,.98+.18*(nx*light[0]+ny*light[1]))
            for p in pieces(plane.intersection(block),'Polygon'):
                # Last clip is to the original inset, not a replacement outline.
                q=rotate(p,angle,origin=(0,0)).intersection(roof)
                for part in pieces(q,'Polygon'):
                    if part.area>1: faces.append((part.simplify(.03,preserve_topology=True),colour,(nx,ny)))
    if not faces: return []
    result=[('roofplane',g,{'colour':colour}) for g,colour,_ in faces]
    edges=unary_union([g.boundary for g,_,_ in faces]).intersection(roof.buffer(-.03))
    outline=roof.buffer(-.08,join_style='mitre').boundary
    # Overlay boundaries can contain sub-millimetre remnants. They collapse at
    # seven-decimal WGS84 precision; discard them before encoding the bundle.
    lines=[line for line in pieces(unary_union([edges,outline]).simplify(.08),'LineString') if line.length>.35]
    if lines: result.append(('roofedge',MultiLineString(lines),{}))
    grain=[]
    for face,_,(nx,ny) in faces:
        inside=face.buffer(-.2)
        if inside.is_empty: continue
        tx,ty=-ny,nx
        projected=[x*tx+y*ty for x,y in face.exterior.coords]
        for n in range(math.ceil(min(projected)/.8),math.floor(max(projected)/.8)+1):
            # Longitudinal roof seams; never claim actual tiles/material.
            q=n*.8
            along=[x*nx+y*ny for x,y in face.exterior.coords]
            a=(tx*q+nx*(min(along)-1),ty*q+ny*(min(along)-1))
            b=(tx*q+nx*(max(along)+1),ty*q+ny*(max(along)+1))
            grain.extend(p for p in pieces(LineString([a,b]).intersection(inside),'LineString') if p.length>1)
    if grain: result.append(('roofgrain',MultiLineString(grain),{}))
    return result
