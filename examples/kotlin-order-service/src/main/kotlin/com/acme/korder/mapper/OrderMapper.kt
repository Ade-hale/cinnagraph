package com.acme.korder.mapper

import org.apache.ibatis.annotations.Insert
import org.apache.ibatis.annotations.Mapper
import org.apache.ibatis.annotations.Select

@Mapper
interface OrderMapper {
    @Select("select * from korders where id = #{id}")
    fun selectOrder(id: Long): String

    @Insert("insert into korders (body) values (#{body})")
    fun insertOrder(body: String): Int
}
