package com.acme.order.mapper;

import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

@Mapper
public interface OrderMapper {
    String selectOrder(@Param("id") long id);
    int insertOrder(String body);
    int insertItem(String body);
    int updateStatus(@Param("id") long id, @Param("status") String status);
}
