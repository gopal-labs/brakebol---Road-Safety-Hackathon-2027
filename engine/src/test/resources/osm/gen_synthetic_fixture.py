import json, math
R=6371008.8
LAT0, LON0 = 12.9700, 77.5900
def off(lat, lon, dn, de):
    return lat + dn/R*180/math.pi, lon + de/(R*math.cos(math.radians(lat)))*180/math.pi
nid=[100]
def N():
    nid[0]+=1; return nid[0]
def path_with_turn(lat, lon, b0, straight1, radius, turn_deg, straight2, step=10.0):
    """start at (lat,lon) heading b0 (deg), go straight1, arc radius turning right by turn_deg, then straight2"""
    pts=[(lat,lon)]; x=y=0.0; b=math.radians(b0)
    def add(dist):
        nonlocal x,y
        n=max(1,int(round(dist/step)))
        for _ in range(n):
            x+=math.sin(b)*dist/n; y+=math.cos(b)*dist/n
            pts.append(off(lat,lon,y,x))
    add(straight1)
    if turn_deg:
        arc=radius*math.radians(abs(turn_deg)); n=max(2,int(round(arc/5)))
        for _ in range(n):
            b+=math.radians(turn_deg)/n/2
            x+=math.sin(b)*arc/n; y+=math.cos(b)*arc/n
            b+=math.radians(turn_deg)/n/2
            pts.append(off(lat,lon,y,x))
    add(straight2)
    return pts
els=[]
def way(wid, pts, tags):
    ids=[N() for _ in pts]
    els.append(dict(type="way", id=wid, nodes=ids, geometry=[dict(lat=round(a,7), lon=round(b,7)) for a,b in pts], tags=tags))
    return ids, pts
# 1001: tertiary two-way, 90° right bend radius 30 m
w1=way(1001, path_with_turn(LAT0, LON0, 0, 200, 30, 90, 200), dict(highway="tertiary", name="Test Ghat Road"))
# 1002: primary one-way straight 400 m (with a hump node on it)
p2=path_with_turn(*off(LAT0,LON0,0,600), 0, 400, 0, 0, 0)
w2=way(1002, p2, dict(highway="primary", oneway="yes", name="Straight One-way"))
# 1003: secondary one-way, 80° left bend radius 35 m
way(1003, path_with_turn(*off(LAT0,LON0,0,1200), 90, 150, 35, -80, 150), dict(highway="secondary", oneway="yes"))
# 1004: residential 90° corner (residential is not used for curve detection)
way(1004, [off(LAT0,LON0,-800,0), off(LAT0,LON0,-700,0), off(LAT0,LON0,-700,100)], dict(highway="residential"))
# 1005: roundabout (excluded)
rb=[off(LAT0,LON0,-1500+20*math.cos(t), 20*math.sin(t)) for t in [i*2*math.pi/12 for i in range(13)]]
way(1005, rb, dict(highway="tertiary", junction="roundabout"))
# 1006: primary gentle curve 30° over ~300 m (not sharp)
way(1006, path_with_turn(*off(LAT0,LON0,-2500,0), 0, 100, 573, 30, 100), dict(highway="primary"))
def node(i, dn, de, tags=None):
    la,lo=off(LAT0,LON0,dn,de); e=dict(type="node", id=i, lat=round(la,7), lon=round(lo,7))
    if tags is not None: e["tags"]=tags
    els.append(e)
hump_lat, hump_lon = p2[20]
els.append(dict(type="node", id=w2[0][20], lat=round(hump_lat,7), lon=round(hump_lon,7), tags={"traffic_calming":"hump"}))
node(5002, 3000, 0, {"highway":"crossing","crossing":"marked"})
node(7001, 3080, 0, {"amenity":"school","name":"Test School"})
node(5003, 4000, 0, {"highway":"crossing"})
for k in range(10): node(8000+k, 4000+30*math.cos(k), 30*math.sin(k))        # shop skeletons
node(5005, 5000, 0, {"traffic_calming":"chicane"})
node(5006, 6000, 0, {"hazard":"dangerous_curve"})
node(5007, 7000, 0, {"hazard":"animal_crossing"})
node(5008, 8000, 0, {"railway":"level_crossing","crossing":"barrier"})
node(5009, 9000, 0, {"highway":"crossing"})
node(5010, 10000, 0, {"crossing":"zebra"})
c=off(LAT0,LON0,10100,0)
els.append(dict(type="way", id=2001, center=dict(lat=round(c[0],7), lon=round(c[1],7)), tags={"amenity":"school"}))
node(5011, 11000, 0, {"highway":"crossing"})
node(7002, 11060, 0, {"amenity":"marketplace"})
doc=dict(version=0.6, generator="BrakeBol synthetic fixture (hand-made geometry, not OSM data)",
         osm3s=dict(timestamp_osm_base="2026-12-23T00:00:00Z"), elements=els)
json.dump(doc, open("overpass_synthetic.json","w"), indent=0)
# python check of the curve rule (arm 35, min arm 20)
def hav(a,b):
    p1,p2=math.radians(a[0]),math.radians(b[0]); dp=p2-p1; dl=math.radians(b[1]-a[1])
    h=math.sin(dp/2)**2+math.cos(p1)*math.cos(p2)*math.sin(dl/2)**2; return 2*R*math.asin(min(1,math.sqrt(h)))
def brg(a,b):
    p1,p2=math.radians(a[0]),math.radians(b[0]); dl=math.radians(b[1]-a[1])
    return (math.degrees(math.atan2(math.sin(dl)*math.cos(p2), math.cos(p1)*math.sin(p2)-math.sin(p1)*math.cos(p2)*math.cos(dl)))+360)%360
for e in els:
    if e["type"]!="way" or "geometry" not in e: continue
    pts=[(g["lat"],g["lon"]) for g in e["geometry"]]
    cum=[0]
    for i in range(1,len(pts)): cum.append(cum[-1]+hav(pts[i-1],pts[i]))
    def at(d):
        i=1
        while i<len(pts)-1 and cum[i]<d: i+=1
        seg=cum[i]-cum[i-1]; f=0 if seg<=0 else min(1,max(0,(d-cum[i-1])/seg))
        return (pts[i-1][0]+(pts[i][0]-pts[i-1][0])*f, pts[i-1][1]+(pts[i][1]-pts[i-1][1])*f)
    best=0
    for i in range(1,len(pts)-1):
        bk=min(35,cum[i]); fw=min(35,cum[-1]-cum[i])
        if bk<20 or fw<20: continue
        a=at(cum[i]-bk); b=at(cum[i]+fw)
        t=abs(((brg(pts[i],b)-brg(a,pts[i]))%360+540)%360-180); best=max(best,t)
    print(e["id"], e["tags"].get("highway"), "max turn %.1f"%best, "len %.0f"%cum[-1])
