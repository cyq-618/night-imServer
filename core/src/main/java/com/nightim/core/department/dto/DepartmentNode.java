package com.nightim.core.department.dto;

import java.util.List;

/** 部门树节点。仅包含 ACTIVE 部门；父部门被停用时，子部门提升为根节点，避免通讯录整棵子树消失。 */
public record DepartmentNode(
    /** 部门 ID。 */
    long id,
    /** 部门名称。 */
    String name,
    /** 同级排序值。 */
    int sortOrder,
    /** 子部门节点。 */
    List<DepartmentNode> children) {}
