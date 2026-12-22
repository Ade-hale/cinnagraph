package com.acme.shop.dao;

/** No @Mapper on purpose: the XML namespace is the source of truth here. */
public interface ItemMapper {
    String findName(long id);
    int insertItem(String name);
}
