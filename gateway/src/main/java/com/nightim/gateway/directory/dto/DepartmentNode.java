package com.nightim.gateway.directory.dto;

import java.util.List;

public record DepartmentNode(
    /** 部门 ID。 */
    long id,
    /** 部门名称。 */
    String name,
    /** 排序值。 */
    int sortOrder,
    /** 子部门列表。 */
    List<DepartmentNode> children) {}
