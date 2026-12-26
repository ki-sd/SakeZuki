package com.sakezuki.backend.ugc;

import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import java.util.List;

@Mapper
interface AdminSakeMapper {
    record Item(long no, String nameJa, String nameKo, String breweryJa, String breweryKo,
                String prefecture, String sakeType, String imageUrl) {}
    record RightsItem(long no, String nameJa, String nameKo, String breweryJa, String breweryKo,
                      String prefecture, String sakeType, String imageUrl, String sourceType, String publicState) {}
    record Detail(long no, String nameJa, String nameKo, String breweryJa, String breweryKo,
                  String prefecture, String sakeType, String imageUrl, String nameKana, long breweryNo,
                  Long brandNo, String brandJa, String brandKo, String rice, String riceKo, String yeast,
                  String yeastKo, String sakeMeterValue, String acidity, String polishingRatio,
                  String alcoholPercentage, Integer capacityMl, String variant, boolean hasProfile, String version) {}
    record Source(String system, String url, String status) {}

    List<Item> list(@Param("q") String q, @Param("number") Long number, @Param("region") String region, @Param("type") String type,
                    @Param("image") Boolean image, @Param("after") long after);
    List<RightsItem> rightsList(@Param("q") String q, @Param("number") Long number, @Param("region") String region,
                                @Param("image") Boolean image, @Param("after") long after,
                                @Param("source") String source, @Param("state") String state);
    RightsItem rightsItem(@Param("number") long number);
    Detail detail(@Param("id") long id);

    @Select("SELECT DISTINCT prefecture FROM BREWERY WHERE TRIM(prefecture) != '' ORDER BY prefecture")
    List<String> regions();

    @Select("SELECT DISTINCT sake_type FROM SAKE WHERE TRIM(sake_type) != '' ORDER BY sake_type")
    List<String> types();

    @Select("SELECT source_system,canonical_url,review_status FROM SAKE_SOURCE WHERE sake_no=#{id} ORDER BY no")
    List<Source> sources(@Param("id") long id);
}
