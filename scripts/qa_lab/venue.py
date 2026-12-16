"""Physical overworld fixtures for QA only; RCON, no datapack or command blocks."""
from __future__ import annotations

from contextlib import contextmanager
from dataclasses import dataclass

import re
import time

FLOOR, GROUND = 200, 201
SPAWN = (44, 201, 44)
COMBAT = {"pvp": (192, 201, 0), "pve": (288, 201, 0)}
X_NAV, Z_NAV = 112, 96
MATERIAL = "deepslate_bricks"
SEQUENCES_128 = (
    (12,2,1,7,10,11,3,6), (1,10,4,5,13,3,11,2),
    (2,6,5,1,3,8,14,11), (1,2,10,7,12,5,8,4),
    (13,1,7,10,11,5,12,8), (10,3,4,2,1,8,7,14),
    (8,1,2,10,14,3,12,13), (6,2,12,1,10,7,3,13),
    (4,5,1,2,10,13,8,12), (3,8,6,14,12,2,13,10),
)
SEQUENCES_192 = (
    (6,8,14,10,5,3,12,7,2,4,1,13), (2,3,10,1,4,8,6,13,7,5,14,11),
    (7,10,11,13,1,8,6,4,3,14,2,12), (8,7,3,11,10,14,1,6,2,5,12,4),
    (8,13,5,10,11,14,8,13,5,10,11,14), (14,1,12,5,11,10,14,4,12,2,7,13)
)
TILE_NAMES = {
    1:"双格水沟",2:"高墙绕行",3:"整格台阶",4:"半格台阶",5:"梯子上下",
    6:"栅栏绕行",7:"石墙绕行",8:"三道木门",10:"高台落水",
    11:"深坑台阶",12:"混合窄桥",13:"栅栏门",14:"深渊绕行",
}


@dataclass(frozen=True)
class Route:
    id: str
    x: int
    z: int
    modules: tuple[int, ...]

    @property
    def length(self) -> int:
        return len(self.modules) * 16

    @property
    def start(self) -> tuple[int, int, int]:
        return self.x, FLOOR, self.z + 16

    @property
    def goal(self) -> tuple[int, int, int]:
        return self.x + self.length - 1, FLOOR, self.z + 16

    @property
    def bounds(self) -> tuple[int, int, int, int]:
        return self.x-1, self.z, self.x+self.length, self.z+31


ROUTES = tuple(Route(f"{len(s)*16}-{i+1:02}", X_NAV, Z_NAV + lane*48, tuple(s))
               for lane,(i,s) in enumerate([*enumerate(SEQUENCES_128),*enumerate(SEQUENCES_192)]))
QUICK_IDS = ("128-01", "192-02")
BAD_COMMAND = re.compile(r"unknown|incorrect|wrong|invalid|too many blocks|not loaded|outside of the world",
                         re.IGNORECASE)


def _cmd(ctx, command: str, *, optional: bool = False) -> str:
    output = (ctx.cmd(command) or "").strip()
    if not optional and BAD_COMMAND.search(output):
        raise RuntimeError(f"{command}: {output}")
    return output


def check_block(ctx, pos: tuple[int,int,int], block: str) -> bool:
    return "Test passed" in _cmd(ctx, f"execute if block {' '.join(map(str,pos))} minecraft:{block}")


def _fill(ctx, x, y, z, xx, yy, zz, block) -> None:
    if not (x <= xx and y <= yy and z <= zz):
        raise ValueError("invalid fill bounds")
    if (xx-x+1)*(yy-y+1)*(zz-z+1) > 32768:
        raise ValueError("fill is larger than 32768 blocks")
    _cmd(ctx, f"fill {x} {y} {z} {xx} {yy} {zz} minecraft:{block}")


def _set(ctx, x,y,z, block) -> None:
    _cmd(ctx, f"setblock {x} {y} {z} minecraft:{block}")


@contextmanager
def loaded(ctx, bounds):
    """Load only the given rectangle, then remove only chunks we added."""
    x,z,xx,zz = bounds
    positions = [(a*16,b*16) for a in range(x//16,xx//16+1) for b in range(z//16,zz//16+1)]
    existing = _cmd(ctx, "forceload query", optional=True)
    active = {(int(a)*16,int(b)*16) for a,b in re.findall(r"\[(-?\d+),\s*(-?\d+)\]",existing)}
    # Query output can be truncated by RCON; isolated QA worlds intentionally
    # must not have unrelated force-loaded chunks.
    match = re.search(r"(\d+) force loaded", existing)
    if match and int(match[1]) > len(active):
        raise RuntimeError("forceload query truncated; use a clean QA world")
    if len(positions) > 256:
        raise ValueError("too many QA chunks")
    try:
        _cmd(ctx, f"forceload add {x} {z} {xx} {zz}")
        deadline = time.monotonic()+25
        for i in range(0,len(positions),12):
            cmd = "execute " + " ".join(f"if loaded {a} {FLOOR} {b}" for a,b in positions[i:i+12])
            while "Test passed" not in _cmd(ctx,cmd):
                if time.monotonic() > deadline:
                    raise TimeoutError(f"arena chunks unavailable: {bounds}")
                time.sleep(.20)
        yield
    finally:
        if not active.intersection(positions):
            _cmd(ctx, f"forceload remove {x} {z} {xx} {zz}", optional=True)
        else:
            for a,b in positions:
                if (a,b) not in active:
                    _cmd(ctx, f"forceload remove {a} {b}", optional=True)


def _rim(ctx,x,z,xx,zz,y,yy,block):
    _fill(ctx,x,y,z,xx,yy,z,block)
    _fill(ctx,x,y,zz,xx,yy,zz,block)
    _fill(ctx,x,y,z,x,yy,zz,block)
    _fill(ctx,xx,y,z,xx,yy,zz,block)


def _platform(ctx):
    with loaded(ctx,(-8,-8,47,47)):
        for y in range(191,FLOOR+1):
            _fill(ctx,-8,y,-8,47,y,47,"stone" if y>=198 else "tuff")
        # High clearance; split to keep each command below the vanilla fill cap.
        for y in (201,211,221):
            _fill(ctx,-8,y,-8,47,y+9,47,"air")
        _rim(ctx,-8,-8,47,47,201,202,"bedrock")
        _rim(ctx,-8,-8,47,47,199,199,"oxidized_cut_copper")
        excludes = {(a,b) for a in range(8,11) for b in range(12,15)} | {
            (4,4),(5,4),(4,6),(7,4),(2,8),(6,4),(12,12),(13,13)
        }
        for x in range(-5,45,7):
            for z in range(-2,41,7):
                if (x,z) not in excludes:
                    _set(ctx,x,FLOOR,z,"jack_o_lantern")
        for x,z in ((-7,-7),(-7,46),(46,-7),(46,46)):
            _fill(ctx,x,201,z,x,204,z,"waxed_oxidized_cut_copper")
            _set(ctx,x,205,z,"sea_lantern")
        _fill(ctx,8,FLOOR,12,10,FLOOR,14,"water")
        _set(ctx,44,200,44,"water")
        _cmd(ctx,"setworldspawn 44 201 44")
        # First boot of a void world can spawn preconfigured dummies below the
        # island. Park them immediately once there is a safe floor.
        for actor in getattr(ctx,"actors",()):
            if not re.fullmatch(r"[A-Za-z0-9_]{1,16}",actor):
                raise ValueError("invalid QA actor")
            for _ in range(3):
                _cmd(ctx,f"angela set {actor} online",optional=True)
                teleported=_cmd(ctx,f"tp {actor} 43.5 201 44.5",optional=True)
                if "Teleported" in teleported:
                    _cmd(ctx,f"spawnpoint {actor} 44 201 44")
                    break
                time.sleep(.20)
            else:
                raise RuntimeError(f"could not park configured QA actor: {actor}")
        for a in getattr(ctx, "actors", ()):
            if re.fullmatch(r"[A-Za-z0-9_]{1,16}", a):
                _cmd(ctx,f"spawnpoint {a} 44 201 44",optional=True)
                _cmd(ctx,f"tp {a} 43.5 201 44.5",optional=True)
        for pos,block in (((4,191,4),"tuff"),((4,200,4),"stone"),((4,201,4),"air"),
                          ((47,201,47),"bedrock"),((9,200,13),"water"),((44,200,44),"water")):
            if not check_block(ctx,pos,block):
                raise RuntimeError(f"main platform integrity: {pos} != {block}")


def _combat(ctx, center, accent):
    x,_,z = center
    a,b,c,d = x-19,z-19,x+19,z+19
    with loaded(ctx,(a,b,c,d)):
        _fill(ctx,a,195,b,c,199,d,"deepslate_tiles")
        _fill(ctx,a,FLOOR,b,c,FLOOR,d,"smooth_stone")
        _fill(ctx,a,201,b,c,214,d,"air")
        _rim(ctx,a,b,c,d,201,204,"polished_deepslate")
        _rim(ctx,a,b,c,d,FLOOR,FLOOR,accent)
        _rim(ctx,a,b,c,d,205,205,accent)
        for xx in range(x-15,x+16,6):
            for zz in range(z-15,z+16,6):
                _set(ctx,xx,FLOOR,zz,"sea_lantern")
        for xx,zz in ((a,b),(a,d),(c,b),(c,d)):
            _fill(ctx,xx,206,zz,xx,209,zz,accent)
            _set(ctx,xx,210,zz,"sea_lantern")
        for pos,block in (((x,200,z),"smooth_stone"),((x,201,z),"air"),((a,204,b),"polished_deepslate")):
            if not check_block(ctx,pos,block):
                raise RuntimeError(f"combat arena integrity: {pos} != {block}")


class Tile:
    """16×32 obstacle module; public old layout translated to y200."""
    def __init__(self,ctx,n,x,z):
        self.ctx,self.n,self.x,self.z = ctx,n,x,z

    def fill(self,x,y,z,xx,yy,zz,material):
        assert 0 <= x <= xx <16 and 0 <= z <= zz <32 and 56 <= y <= yy <=77
        _fill(self.ctx,self.x+x,y+136,self.z+z,self.x+xx,yy+136,self.z+zz,material)

    def put(self,x,y,z,material):
        _set(self.ctx,self.x+x,y+136,self.z+z,material)

    def barrier(self,x,lo,hi,material=MATERIAL,height=77):
        if lo>1: self.fill(x,65,1,x,height,lo-1,material)
        if hi<30: self.fill(x,65,hi+1,x,height,30,material)

    def ditch(self,x,xx,z,zz):
        self.fill(x,56,z,xx,64,zz,"air")

    def deck(self,x,h,m="cut_copper"):
        full=int(h)
        if full: self.fill(x,65,1,x,64+full,30,m)
        if h>full: self.fill(x,65+full,1,x,65+full,30,"cut_copper_slab[type=bottom]")

    def gate(self,x,z,block,is_door=False):
        self.barrier(x,z,z)
        # Gates are shorter but need unobstructed player head space too.
        self.fill(x,67,z,x,77,z,MATERIAL)
        if is_door:
            for y,half in [(65,"lower"),(66,"upper")]:
                self.put(x,y,z,f"{block}[facing=east,half={half},hinge=left,open=false,powered=false]")
        else:
            self.put(x,65,z,f"{block}[facing=east,open=false,powered=false]")

    def base(self):
        self.fill(0,56,0,15,63,31,"tuff")
        self.fill(0,64,0,15,64,31,"smooth_stone")
        self.fill(0,65,0,15,77,31,"air")
        for z in (0,31):
            self.fill(0,65,z,15,77,z,MATERIAL)
            self.fill(0,67,z,15,67,z,"sea_lantern")
        self.barrier(0,15,17)

    def obstacles(self):
        n=self.n
        if n==1:
            self.fill(7,60,1,8,64,30,"air")
            self.fill(7,60,1,8,60,30,"blue_concrete")
            self.fill(7,61,1,8,61,30,"water")
            self.fill(7,62,15,7,64,17,"ladder[facing=east]")
        elif n==2:
            self.barrier(7,23,25,"black_concrete")
        elif n==3:
            for x,h in enumerate((1,2,3,4,5,5,4,3,2,1),3): self.deck(x,h)
        elif n==4:
            for x in range(4,12): self.deck(x,[.5,1,1.5,2,2,1.5,1,.5][x-4])
        elif n==5:
            self.fill(7,65,1,7,77,30,"deepslate_bricks")
            self.fill(7,65,15,7,69,17,"cut_copper")
            self.fill(7,70,15,7,77,17,"air")
            self.fill(6,65,15,6,69,17,"ladder[facing=west]")
            self.fill(8,65,15,8,69,17,"ladder[facing=east]")
        elif n in (6,7):
            f="oak_fence" if n==6 else "cobblestone_wall"
            other="spruce_fence" if n==6 else "mossy_cobblestone_wall"
            self.barrier(5,8,10,f,65)
            self.barrier(10,22,24,other,65)
        elif n==8:
            for x,z,wood in [(4,16,"oak"),(8,20,"spruce"),(12,16,"mangrove")]:
                self.gate(x,z,wood+"_door",True)
        elif n==10:
            for x,h in [(3,1),(4,2),(5,3),(6,4),(7,4)]: self.deck(x,h,"prismarine_bricks")
            self.fill(8,60,1,12,64,30,"air")
            self.fill(8,60,1,12,60,30,"prismarine")
            self.fill(8,61,1,12,63,30,"water")
            for x,h in [(10,61),(11,62),(12,63)]: self.fill(x,61,1,x,h,30,"prismarine_bricks")
        elif n==11:
            self.fill(4,57,1,11,64,30,"air")
            self.fill(4,57,1,11,57,30,"polished_deepslate")
            self.fill(4,58,15,4,64,17,"ladder[facing=east]")
            for x in range(5,12): self.fill(x,58,1,x,53+x,30,"polished_deepslate")
        elif n==12:
            self.barrier(3,8,10,"black_concrete")
            self.fill(6,60,1,8,64,30,"air")
            self.fill(6,60,1,8,60,30,"prismarine")
            self.fill(6,61,1,8,61,30,"water")
            self.fill(6,64,18,8,64,18,"iron_block")
            for z in (17,19):
                self.fill(6,64,z,8,64,z,"iron_block")
                self.fill(6,65,z,8,65,z,"iron_bars")
            self.barrier(12,22,24)
        elif n==13:
            self.gate(5,12,"oak_fence_gate")
            self.gate(10,21,"spruce_fence_gate")
        elif n==14:
            self.ditch(3,7,1,22)
            self.ditch(9,13,9,30)
        else: raise ValueError(n)

BANK = {n:(352+(i%7)*16,96+(i//7)*32) for i,n in enumerate(TILE_NAMES)}
BANK_BOUNDS = (352,96,463,159)


def _build_bank(ctx):
    for n,(x,z) in BANK.items():
        t=Tile(ctx,n,x,z)
        t.base()
        t.obstacles()
        # Ground-level seam lighting is traversable and not an obstacle.
        t.put(0,64,15,"sea_lantern")
        t.put(0,64,17,"sea_lantern")


def _lay_lane(ctx, route):
    x,z=route.x,route.z
    for j,n in enumerate(route.modules):
        sx,sz=BANK[n]
        dx=x+j*16
        _cmd(ctx,f"clone {sx} 192 {sz} {sx+15} 213 {sz+31} {dx} 192 {z} replace normal")
    end=route.goal[0]
    for a,b in ((1,14),(18,30)):
        _fill(ctx,end,201,z+a,end,213,z+b,MATERIAL)
    for cap in (x-1,end+1):
        _fill(ctx,cap,201,z+15,cap,213,z+17,MATERIAL)
    _set(ctx,*route.start,"gold_block")
    _set(ctx,*route.goal,"diamond_block")
    # Signs are intentionally outside the route floor/air space.
    _fill(ctx,x,214,z,x+4,214,z,"waxed_oxidized_cut_copper")
    _set(ctx,x+4,215,z,"sea_lantern")
    result=validate_lane(ctx,route)
    if result:
        raise RuntimeError(f"{route.id} fixture invalid: {result}")


def validate_lane(ctx,route):
    x,z=route.x,route.z
    required=[(route.start,"gold_block"),(route.goal,"diamond_block"),
              ((x-1,202,z+16),MATERIAL),((x+route.length,202,z+16),MATERIAL)]
    for j in range(len(route.modules)):
        a=x+16*j
        required.extend([((a,207,z),MATERIAL),((a+15,207,z+31),MATERIAL),
                         ((a,202,z+16),"air")])
    # Group asserts into short RCON packets and identify the offending cell.
    for i in range(0,len(required),12):
        batch=required[i:i+12]
        command="execute "+" ".join(f"if block {a} {b} {c} minecraft:{k}"
                                    for (a,b,c),k in batch)
        if "Test passed" not in _cmd(ctx,command):
            return [f"{pos}!={material}" for pos,material in batch
                    if not check_block(ctx,pos,material)]
    return []


def build_routes(ctx, routes):
    selected = tuple(routes)
    if selected:
        with loaded(ctx,BANK_BOUNDS):
            _build_bank(ctx)
            for route in selected:
                with loaded(ctx,route.bounds):
                    _lay_lane(ctx,route)
    return selected


def build(ctx, routes=None):
    """Generate all immutable fixtures; replaces only the reserved QA coordinates."""
    _platform(ctx)
    _combat(ctx,COMBAT["pvp"],"red_concrete")
    _combat(ctx,COMBAT["pve"],"lime_concrete")
    # Mob spawning suppression does not inhibit explicit summon in combat.
    for rule,val in (("spawn_mobs","false"),("spawn_monsters","false"),
                     ("spawn_wandering_traders","false"),("respawn_radius","0"),
                     ("advance_time","false"),("advance_weather","false")):
        _cmd(ctx,f"gamerule minecraft:{rule} {val}")
    _cmd(ctx,"time set midnight")
    _cmd(ctx,"weather clear")
    _cmd(ctx,"angela config set keep_inventory_on_death true")
    selected = build_routes(ctx, ROUTES if routes is None else routes)
    _cmd(ctx,"save-all flush")
    return {"status":"PASS","spawn":SPAWN,"combat":COMBAT,"navigation_routes":[r.id for r in selected]}
