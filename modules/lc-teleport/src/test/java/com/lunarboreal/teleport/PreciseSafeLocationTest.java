package com.lunarboreal.teleport;

import org.bukkit.Location;
import org.bukkit.Material;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class PreciseSafeLocationTest {
    private AutoCloseable materials;

    @BeforeEach void installMaterials() throws Exception { materials = RespawnTestWorld.materials(); }
    @AfterEach void restoreMaterials() throws Exception { materials.close(); }

    private RespawnTestWorld cave(String name) {
        var fixture = new RespawnTestWorld(name).ground(100);
        for (int x = -2; x <= 2; x++)
            for (int z = -2; z <= 2; z++)
                for (int y = 20; y <= 23; y++) fixture.set(x, y, z, Material.AIR);
        return fixture;
    }

    @Test void undergroundCarpetPreservesTheExactHomeAndTpaDestination() {
        var fixture = cave("carpet").set(0, 20, 0, Material.WHITE_CARPET);
        Location target = new Location(fixture.world, .35, 20.0625, .6, 113, -12);
        assertEquals(target, SafeLocation.find(target, 2));
        assertEquals(0, fixture.writes);
    }

    @Test void slabsAndSnowKeepTheirFractionalHeightBelowTheSurface() {
        for (Material material : new Material[]{Material.STONE_SLAB, Material.SNOW}) {
            var fixture = cave(material.name()).set(0, 20, 0, material);
            double top = material == Material.STONE_SLAB ? .5 : .125;
            Location target = new Location(fixture.world, .5, 20 + top, .5);
            assertEquals(target, SafeLocation.find(target, 2));
        }
    }

    @Test void clippedCarpetPositionIsRaisedToItsCollisionSurface() {
        var fixture = cave("clipped").set(0, 20, 0, Material.WHITE_CARPET);
        assertEquals(new Location(fixture.world, .5, 20.0625, .5),
                SafeLocation.find(new Location(fixture.world, .5, 20, .5), 2));
    }

    @Test void nearbyCaveFloorIsSelectedBeforeTheSurfaceAboveAnObstruction() {
        var fixture = cave("obstruction").set(0, 20, 0, Material.STONE).set(0, 21, 0, Material.STONE);
        Location target = new Location(fixture.world, .5, 20, .5);
        Location result = SafeLocation.find(target, 2);
        assertNotNull(result);
        assertEquals(20, result.getY());
        assertNotEquals(target.getBlockX() + ":" + target.getBlockZ(),
                result.getBlockX() + ":" + result.getBlockZ());
    }

    @Test void actualPlayerWidthRejectsAnAdjacentWallAtTheOriginalCoordinates() {
        var fixture = cave("wall").set(1, 20, 0, Material.STONE).set(1, 21, 0, Material.STONE);
        Location target = new Location(fixture.world, .9, 20, .5);
        Location result = SafeLocation.find(target, 1);
        assertNotNull(result);
        assertEquals(new Location(fixture.world, .5, 20, .5), result);
    }

    @Test void originalCoordinatesOutsideTheWorldBorderAreNotKept() {
        var fixture = new RespawnTestWorld("border").border(0, 0, 4);
        Location target = new Location(fixture.world, 1.9, 80, .5);
        assertNotEquals(target, SafeLocation.find(target, 1));
    }
}
