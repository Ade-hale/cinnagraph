package com.acme.shop.service;

import com.acme.shop.dao.ItemMapper;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class ShopServiceImpl implements ShopService {
    private final ItemMapper itemMapper;
    private final KafkaTemplate<String, String> kafkaTemplate;
    public ShopServiceImpl(ItemMapper itemMapper, KafkaTemplate<String, String> kafkaTemplate) {
        this.itemMapper = itemMapper;
        this.kafkaTemplate = kafkaTemplate;
    }

    public String describe(long id) { return itemMapper.findName(id); }

    @Transactional
    public String create(String name) {
        itemMapper.insertItem(name);
        kafkaTemplate.send("item-created", name);
        return name;
    }
}
