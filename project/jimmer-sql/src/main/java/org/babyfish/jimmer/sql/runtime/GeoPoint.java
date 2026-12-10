package org.babyfish.jimmer.sql.runtime;

import java.util.Objects;

/**
 * 地理点 —— 经纬度对（坐标系恒为 WGS-84 / SRID 4326）。
 *
 * <p>jimmer 的**内置空间类型**：实体属性直接声明成本类型即可。
 * 库侧是原生空间列（MySQL {@code point} / PostgreSQL {@code geography} /
 * SQL Server {@code geography} / Oracle {@code MDSYS.SDO_GEOMETRY}），
 * 读写差异由各方言的 {@link org.babyfish.jimmer.sql.dialect.GeoSupport} 处理，
 * 应用侧不需要写标量提供者，也不需要自己拼 WKT。</p>
 *
 * <p>无参构造 + setter 的普通 bean 形态，JSON 框架按默认方式就能读写。</p>
 */
public class GeoPoint {

    private double lon;

    private double lat;

    public GeoPoint() {
    }

    public GeoPoint(double lon, double lat) {
        this.lon = lon;
        this.lat = lat;
    }

    /** 经度，-180 ~ 180 */
    public double getLon() {
        return lon;
    }

    public void setLon(double lon) {
        this.lon = lon;
    }

    /** 纬度，-90 ~ 90 */
    public double getLat() {
        return lat;
    }

    public void setLat(double lat) {
        this.lat = lat;
    }

    @Override
    public String toString() {
        return "GeoPoint(" + lon + ", " + lat + ")";
    }

    @Override
    public boolean equals(Object o) {
        return o instanceof GeoPoint &&
                Double.compare(lon, ((GeoPoint) o).lon) == 0 &&
                Double.compare(lat, ((GeoPoint) o).lat) == 0;
    }

    @Override
    public int hashCode() {
        return Objects.hash(lon, lat);
    }
}
