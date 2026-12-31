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

import java.awt.image.BufferedImage;
import java.awt.image.IndexColorModel;
import java.io.IOException;
import java.nio.file.Path;
import javax.imageio.ImageIO;

import com.xilinx.rapidwright.placer.cellplacer.report.PlaceAnimation.GifWriter;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

public class TestGifWriter {

    @Test
    public void testKeepsThePaletteOfTheFrame(@TempDir Path dir) throws IOException {
        IndexColorModel palette = new IndexColorModel(1, 2, new byte[] {(byte) 255, 31},
                new byte[] {(byte) 255, 119}, new byte[] {(byte) 255, (byte) 180});
        BufferedImage frame =
                new BufferedImage(8, 8, BufferedImage.TYPE_BYTE_BINARY, palette);
        frame.getRaster().setSample(1, 1, 0, 1);
        Path file = dir.resolve("frame.gif");
        try (GifWriter gif = new GifWriter(file)) {
            gif.add(frame, 10);
        }

        BufferedImage read = ImageIO.read(file.toFile());

        Assertions.assertEquals(0xffffffff, read.getRGB(0, 0));
        Assertions.assertEquals(0xff1f77b4, read.getRGB(1, 1));
    }
}
