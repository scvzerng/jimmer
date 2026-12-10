package org.babyfish.jimmer.sql.dialect;

import org.babyfish.jimmer.sql.runtime.GeoPoint;
import org.babyfish.jimmer.sql.runtime.Reader;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Types;

/**
 * 空间类型（{@link GeoPoint}）的读写支持 —— 由各方言提供。
 *
 * <p>空间列在各库是**原生类型**（MySQL {@code point} / PostgreSQL {@code geography} /
 * SQL Server {@code geography} / Oracle {@code MDSYS.SDO_GEOMETRY}），而应用侧拿的是
 * 一个 {@link GeoPoint}，两边都不互通：写入时库不接受直接绑的对象
 * （MySQL 报 {@code Cannot get geometry object from data you send to the GEOMETRY field}，
 * PostgreSQL 报 {@code column "location" is of type geography but expression is of
 * type character varying}，Oracle 报 {@code ORA-00932}）；读回时各驱动吐的形状又都不一样。
 * 这一层把这两件事按方言收口。</p>
 *
 * <p>方言只需要覆写 {@link Dialect#getGeoSupport()}，不用各自去改
 * {@code jdbcParameter} / {@code resolveJdbcType} / {@code unknownReader}。</p>
 */
public interface GeoSupport {

    /**
     * 写入时的占位符形态 —— 必须恰好含一个 {@code ?}。
     *
     * <p>多数库要在库侧把文本参数转成空间对象，所以占位符要包一层函数，
     * 例如 {@code ST_GeomFromText(?, 4326, 'axis-order=long-lat')}。</p>
     */
    String jdbcParameter();

    /**
     * 把点转成**该库驱动能绑的值**。
     *
     * <p>能绑驱动原生对象的库就直接给原生对象（MySQL 的内部几何二进制、
     * Oracle 用 {@link Connection#createStruct} 造出来的 {@code SDO_GEOMETRY}）；
     * 只能吃文本的库给 WKT 文本，由 {@link #jdbcParameter()} 负责在库侧转换。</p>
     */
    Object toJdbcValue(GeoPoint point, Connection con) throws SQLException;

    /**
     * 写 null 时的占位符形态 —— 必须恰好含一个 {@code ?}。
     *
     * <p>🚩 不是每个库都接受「把 null 喂给 {@link #jdbcParameter()} 的包装函数」：
     * Oracle 的 {@code SDO_GEOMETRY(NULL, 4326)} 直接抛 NPE（ORA-29532），
     * 所以它要换成裸 {@code ?} 配合 {@link #setNull} 的类型名绑定。</p>
     */
    default String nullJdbcParameter() {
        return jdbcParameter();
    }

    /**
     * 写 null 时 {@code PreparedStatement.setNull} 用的 JDBC 类型。
     *
     * <p>🚩 不能用 {@link Types#OTHER} —— Oracle 会报
     * {@code ORA-17004: 列类型无效: 1111}。绑的既然是文本参数，就按文本类型登记。</p>
     */
    default int jdbcType() {
        return Types.VARCHAR;
    }

    /**
     * 绑 null 值 —— 覆盖 {@link #jdbcType()} 不够用的库。
     *
     * <p>🚩 Oracle 的对象类型列要 {@code setNull(index, STRUCT, "MDSYS.SDO_GEOMETRY")}，
     * 少一个类型名参数驱动直接拒绝。</p>
     */
    default void setNull(PreparedStatement stmt, int index) throws SQLException {
        stmt.setNull(index, jdbcType());
    }

    /** 读 —— 把驱动返回的原生形状还原成点。 */
    Reader<GeoPoint> reader();
}
