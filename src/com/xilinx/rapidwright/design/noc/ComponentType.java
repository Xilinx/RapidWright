/*
 * Copyright (c) 2022, Xilinx, Inc.
 * Copyright (c) 2022, Advanced Micro Devices, Inc.
 * All rights reserved.
 *
 * Author Zac Blair, Xilinx Research Labs.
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
package com.xilinx.rapidwright.design.noc;

import java.util.HashMap;
import java.util.Map;

/**
 * Enumerates NOC Site Types.
 */
public enum ComponentType {
    PL_NMU,
    PL_NSU,
    PS_NMU,
    PS_NSU,
    PS_RPU,
    PS_NCI_NMU,
    PS_NCI_NSU,
    PS_CCI_NSU,
    PS_CCI_NMU,
    PMC_NMU,
    PMC_NSU,
    LPD_NMU,
    AIE_NMU,
    AIE_NSU,
    DDRC,
    PCIE_NMU,
    PCIE_NSU,
    HBM_NMU,
    HBM_NSU, 
    HBMMC,
    // Versal Gen 2 (NoC2) client types
    PL_NMU_2,
    PL_NSU_2,
    PS_NMU_2,
    PS_NSU_2,
    PS_RPU_2,
    PS_NCI_NMU_2,
    PS_NCI_NSU_2,
    PS_CCI_NMU_2,
    PS_CCI_NSU_2,
    RPU_NMU_2,
    PMC_NMU_2,
    PMC_NSU_2,
    AIE_NMU_2,
    AIE_NSU_2,
    PCIE_NMU_2,
    PCIE_NSU_2,
    MMI_NMU_2,
    ISP_NMU_2,
    ISP_NSU_2,
    VCU_NMU_2,
    VCU_NSU_2,
    VPP_NMU_2,
    VPP_NSU_2,
    SVIP_NMU_2,
    SVIP_NSU_2,
    SVIP_NMU256_2,
    ISOC_NMU,
    ISOC_NMU_2,
    HNIC_NMU,
    CPM5_NMU,
    HNIC_XBAR_NMU,
    CPM5_XBAR_NMU,
    DPU_NMU,
    DDR5,
    DDR5C,
    DDR5E,
    DDR5X;

    private static Map<String,ComponentType> map;

    static {
        map = new HashMap<>();
        for (ComponentType e : values()) {
            map.put(e.toString(), e);
        }
    }

    public static ComponentType stringToValue(String s) {
        ComponentType type = map.get(s);
        if (type == null) {
            throw new RuntimeException("Unrecognized ComponentType: '" + s 
                    + "', please report/issue a PR to update "
                    + ComponentType.class.getCanonicalName());
        }
        return type;
    }
}
