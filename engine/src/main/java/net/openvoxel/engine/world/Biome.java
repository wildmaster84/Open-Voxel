package net.openvoxel.engine.world;

import net.openvoxel.engine.world.block.BlockRegistry;
import net.openvoxel.engine.world.block.Block;

public final class Biome {

    public final String name;
    public final double minTemp, maxTemp;
    public final double minHumidity, maxHumidity;
    public final int minY, maxY;
    public final Block surface, soil;
    public final boolean isDefault;
    public final boolean hilly;

    public Biome(String name, double minTemp, double maxTemp,
                 double minHumidity, double maxHumidity, int minY, int maxY,
                 Block surface, Block soil, boolean isDefault) {
        this(name, minTemp, maxTemp, minHumidity, maxHumidity, minY, maxY,
                surface, soil, isDefault, false);
    }

    public Biome(String name, double minTemp, double maxTemp,
                 double minHumidity, double maxHumidity, int minY, int maxY,
                 Block surface, Block soil, boolean isDefault, boolean hilly) {
        this.name = name;
        this.minTemp = minTemp; this.maxTemp = maxTemp;
        this.minHumidity = minHumidity; this.maxHumidity = maxHumidity;
        this.minY = minY; this.maxY = maxY;
        this.surface = surface; this.soil = soil;
        this.isDefault = isDefault;
        this.hilly = hilly;
    }

    public boolean matches(double temp, double humidity, int y) {
        return temp >= minTemp && temp <= maxTemp
                && humidity >= minHumidity && humidity <= maxHumidity
                && y >= minY && y <= maxY;
    }
}
