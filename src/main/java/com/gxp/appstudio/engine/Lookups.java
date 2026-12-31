package com.gxp.appstudio.engine;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;

/** Reference data the expressions and option lists need. Rows use the keys of the original master data. */
public interface Lookups {

    /** Rows of one master, for example "product" or "employee". Empty when the master does not exist. */
    List<Map<String, Object>> master(String type);

    /** Roles an employee holds now on an asset. */
    List<String> heldRoles(String employeeId, String assetCode);

    LocalDate today();
}
