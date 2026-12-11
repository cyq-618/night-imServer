package com.nightim.common.nacos;

/** 部署单元在 Nacos 中的服务名，注册与发现两端必须一致。 */
public final class NacosServices {

  public static final String GATEWAY = "night-im-gateway";
  public static final String CORE = "night-im-core";
  public static final String MESSAGE = "night-im-message";
  public static final String CONNECT = "night-im-connect";
  public static final String DISPATCH = "night-im-dispatch";

  /** 创建服务名常量工具。 */
  private NacosServices() {}
}
