package com.nightim.gateway.auth.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.nightim.gateway.auth.entity.UserCredential;
import org.apache.ibatis.annotations.Mapper;

@Mapper
public interface UserCredentialMapper extends BaseMapper<UserCredential> {}
