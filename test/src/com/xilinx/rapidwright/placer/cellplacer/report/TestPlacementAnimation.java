/*
 *
 * Copyright (c) 2026, Advanced Micro Devices, Inc.
 * All rights reserved.
 *
 * Author: Coherent Ho
 *
 * This file is part of RapidWright.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 *
 */

package com.xilinx.rapidwright.placer.cellplacer.report;

import java.io.IOException;
import java.nio.file.Path;
import javax.imageio.ImageIO;
import javax.imageio.ImageReader;
import javax.imageio.stream.ImageInputStream;

import com.xilinx.rapidwright.placer.cellplacer.db.PlacementNetlist;
import com.xilinx.rapidwright.placer.cellplacer.db.ResourceType;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

public class TestPlacementAnimation {

    /** Java keeps font files open once it has drawn text, so draw before the test */
    @BeforeEach
    public void loadFonts(@TempDir Path directory) {
        write(directory.resolve("fonts.gif"));
    }

    private static void write(Path gif) {
        PlacementNetlist.Builder builder = PlacementNetlist.builder();
        builder.addMovable(ResourceType.LUT, 0, 0);
        builder.addFixed(9, 9);
        PlacementAnimation animation = new PlacementAnimation();
        animation.begin(builder.build());
        for (int step = 0; step < 2; step++) {
            animation.update(PlacementListener.Stage.LOWER_BOUND, step, 10, 0,
                    new double[] {step}, new double[] {step});
            animation.update(PlacementListener.Stage.UPPER_BOUND, step, 20, 0,
                    new double[] {step}, new double[] {step});
        }
        animation.write(gif);
    }

    @Test
    public void testGlidesBetweenRecordedPlacements(@TempDir Path directory) throws IOException {
        Path gif = directory.resolve("placement.gif");
        write(gif);
        ImageReader reader = ImageIO.getImageReadersBySuffix("gif").next();
        try (ImageInputStream stream = ImageIO.createImageInputStream(gif.toFile())) {
            reader.setInput(stream);
            // Two placements and the images in between them
            Assertions.assertEquals(6, reader.getNumImages(true));
        }
    }
}
