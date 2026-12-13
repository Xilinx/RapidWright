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

import java.util.ArrayList;
import java.util.List;

/**
 * An ASCII table for the log, either complete or printed row by row: then the
 * columns are as wide as their headers, or as wide as asked for.
 */
public final class LogTable {

    private final String[] header;

    private final int[] widths;

    private final List<String[]> rows = new ArrayList<>();

    public LogTable(String... header) {
        this.header = header;
        widths = new int[header.length];
        widen(header);
    }

    /** Makes every column at least this wide, for rows that come later. */
    public LogTable minWidth(int width) {
        for (int i = 0; i < widths.length; i++) {
            widths[i] = Math.max(widths[i], width);
        }
        return this;
    }

    public LogTable add(Object... cells) {
        String[] row = new String[cells.length];
        for (int i = 0; i < cells.length; i++) {
            row[i] = String.valueOf(cells[i]);
        }
        widen(row);
        rows.add(row);
        return this;
    }

    private void widen(String[] cells) {
        for (int i = 0; i < cells.length; i++) {
            widths[i] = Math.max(widths[i], cells[i].length());
        }
    }

    /** @return The line between the parts of the table */
    public String rule() {
        StringBuilder line = new StringBuilder("+");
        for (int width : widths) {
            for (int i = 0; i < width + 2; i++) {
                line.append('-');
            }
            line.append('+');
        }
        return line.toString();
    }

    /** @return The column names between two rules */
    public String header() {
        return rule() + "\n" + row((Object[]) header) + "\n" + rule();
    }

    /** @return One line of the table, numbers aligned to the right */
    public String row(Object... cells) {
        StringBuilder line = new StringBuilder("|");
        for (int i = 0; i < cells.length; i++) {
            String cell = String.valueOf(cells[i]);
            boolean number = cell.matches("[+-]?[0-9][0-9.eE+%x-]*s?");
            line.append(String.format(number ? " %" + widths[i] + "s |" : " %-" + widths[i] + "s |",
                    cell));
        }
        return line.toString();
    }

    @Override
    public String toString() {
        StringBuilder table = new StringBuilder(header());
        for (String[] row : rows) {
            table.append('\n').append(row((Object[]) row));
        }
        return table.append('\n').append(rule()).toString();
    }
}
