package xyz.wewin.autumn.data.using.demo.controller;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import xyz.wewin.autumn.data.common.meta.MetaClass;
import xyz.wewin.autumn.data.meta.jdbc.MetaMapper;


@RestController
@RequestMapping("/meta-data")
public class MetaDataController {
    /** 按主键取一行，并展示类型化 getter（getString/getBigDecimal/getInt/getLong/getLocalDateTime）。 */
    @GetMapping("/rows/{id}")
    public MetaClass findById(@PathVariable long id) {
        MetaClass row = MetaMapper.findById("meta_student", id)
                .orElseThrow(() -> new IllegalArgumentException("no row with id " + id));
        return row;
    }

}
