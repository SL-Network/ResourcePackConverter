package com.agentdid127.resourcepack.forwards.impl.v1_19.other;

import com.agentdid127.resourcepack.library.Converter;
import com.agentdid127.resourcepack.library.PackConverter;
import com.agentdid127.resourcepack.library.pack.Pack;
import com.agentdid127.resourcepack.library.utilities.Util;
import com.google.gson.Gson;

import java.io.IOException;

/**
 * Re-runs dedicated-atlas exclusion on {@code blocks.json} after later hops
 * have moved textures (armor → {@code entity/equipment}, 26.1 entity folders).
 */
public class BlocksAtlasReservedDirectoryConverter extends Converter {
    private final int to;

    public BlocksAtlasReservedDirectoryConverter(PackConverter packConverter, int to) {
        super(packConverter);
        this.to = to;
    }

    @Override
    public boolean shouldConvert(Gson gson, int from, int to) {
        return to >= Util.getVersionProtocol(gson, "1.19.3");
    }

    @Override
    public void convert(Pack pack) throws IOException {
        AtlasConverter1_19_3.excludeReservedFromBlocks(pack.getWorkingPath(), packConverter.getGson(), to);
    }
}
