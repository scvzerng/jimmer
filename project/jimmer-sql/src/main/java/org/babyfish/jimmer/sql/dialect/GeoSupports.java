package org.babyfish.jimmer.sql.dialect;

import org.babyfish.jimmer.sql.runtime.GeoPoint;
import org.babyfish.jimmer.sql.runtime.Reader;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.sql.Array;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Struct;

/**
 * 各方言的 {@link GeoSupport} 实现。
 *
 * <p>写侧给出该库驱动能绑的值与占位符包装；读侧把各驱动吐出来的形状统一还原成
 * {@link GeoPoint}。</p>
 */
final class GeoSupports {

    private static final int SRID = 4326;

    private static final int WKB_POINT = 1;

    private static final int EWKB_SRID_FLAG = 0x20000000;

    private static final int EWKB_TYPE_MASK = 0x1FFFFFFF;

    private static final int SQL_SERVER_VERSION = 0xE6;

    private static final int SQL_SERVER_COORDINATE_BYTES = 16;

    private GeoSupports() {
    }

    /**
     * 列里存的就是 WKT 文本（{@code varchar2} 之类），读写都不需要库侧转换。
     */
    static final GeoSupport TEXT = new GeoSupport() {

        @Override
        public String jdbcParameter() {
            return "?";
        }

        @Override
        public Object toJdbcValue(GeoPoint point, Connection con) {
            return wkt(point);
        }

        @Override
        public Reader<GeoPoint> reader() {
            return TEXT_READER;
        }
    };

    /**
     * MySQL —— 列是 {@code point}。
     *
     * <p>🚩 写：驱动能直接吃 MySQL 的**内部几何二进制**（{@code SRID(4 字节小端) + WKB}），
     * 不用过 WKT 文本；WKB 的 X 是经度、Y 是纬度（与 {@code axis-order=long-lat} 一致）。</p>
     *
     * <p>🚩 读：驱动把 {@code point} 列当 {@code byte[]} 返回，格式同上；
     * 不能拿 {@code ST_X} 当经度 —— 它会按 SRID 4326 的 lat-long 轴序再解释一次。</p>
     */
    static final GeoSupport MYSQL = new GeoSupport() {

        @Override
        public String jdbcParameter() {
            return "?";
        }

        @Override
        public Object toJdbcValue(GeoPoint point, Connection con) {
            ByteBuffer buffer = ByteBuffer.allocate(25).order(ByteOrder.LITTLE_ENDIAN);
            buffer.putInt(SRID);
            buffer.put((byte) 1);
            buffer.putInt(WKB_POINT);
            buffer.putDouble(point.getLon());
            buffer.putDouble(point.getLat());
            return buffer.array();
        }

        @Override
        public int jdbcType() {
            return java.sql.Types.VARBINARY;
        }

        @Override
        public Reader<GeoPoint> reader() {
            return MYSQL_READER;
        }
    };

    /**
     * PostgreSQL / PostGIS —— 列是 {@code geography}。
     *
     * <p>🚩 写：库不接受直接绑的文本（{@code column "location" is of type geography
     * but expression is of type character varying}），必须库侧 {@code ST_GeogFromText} 转。</p>
     *
     * <p>🚩 读：驱动返回 {@code PGobject}，值是 hex EWKB（字节序 + 带标志位的类型 +
     * 可选 SRID + 两个 double）。这里不引用 {@code PGobject} 类（方言不依赖驱动），
     * 它的 {@code toString()} 就是值本身。</p>
     */
    static final GeoSupport POSTGRES = new GeoSupport() {

        @Override
        public String jdbcParameter() {
            return "ST_GeogFromText(?)";
        }

        @Override
        public Object toJdbcValue(GeoPoint point, Connection con) {
            return wkt(point);
        }

        @Override
        public Reader<GeoPoint> reader() {
            return POSTGRES_READER;
        }
    };

    /**
     * SQL Server —— 列是 {@code geography}。
     *
     * <p>🚩 写：{@code nvarchar} 参数会被隐式转成 {@code geography}，不用包。</p>
     *
     * <p>🚩 读：JTDS 把 {@code geography} 列当 {@code image} 返回，拿到的是 SQL Server
     * 内部序列化二进制的十六进制串。坐标从尾部往前数 16 字节（纬度在前、经度在后），
     * 不硬编码前缀长度 —— 前缀随 SRID 与几何类型变化，但 POINT 的两个坐标永远在最后。</p>
     */
    static final GeoSupport SQL_SERVER = new GeoSupport() {

        @Override
        public String jdbcParameter() {
            return "?";
        }

        @Override
        public Object toJdbcValue(GeoPoint point, Connection con) {
            return wkt(point);
        }

        @Override
        public Reader<GeoPoint> reader() {
            return SQL_SERVER_READER;
        }
    };

    /**
     * Oracle —— 列是 {@code MDSYS.SDO_GEOMETRY}。
     *
     * <p>🚩 写：库没有「VARCHAR2 → SDO_GEOMETRY」的隐式转换（ORA-00932），
     * 必须用 12.1 起的 {@code SDO_GEOMETRY(wkt VARCHAR2, srid NUMBER)} 构造器在库侧转。</p>
     *
     * <p>🚩 读：驱动返回 {@code oracle.sql.STRUCT}，属性顺序是
     * {@code SDO_GTYPE, SDO_SRID, SDO_POINT, SDO_ELEM_INFO_ARRAY, SDO_ORDINATE_ARRAY}；
     * 点的坐标优先取 {@code SDO_POINT}（gtype 2001 就是点），没有再退到
     * {@code SDO_ORDINATE_ARRAY}。这里只认 JDK 的 {@link Struct} / {@link Array} 接口，
     * 方言不依赖 ojdbc。</p>
     */
    static final GeoSupport ORACLE = new GeoSupport() {

        /**
         * 🚩 **占位符恒为裸 {@code ?}** —— 值是驱动原生的 {@code SDO_GEOMETRY} STRUCT。
         * 不能包库侧函数：批量保存的 SQL 模板在渲染时还不知道值是不是 null，
         * 而 {@code SDO_GEOMETRY(NULL, 4326)} 会在库侧抛 NPE（ORA-29532）。
         */
        @Override
        public String jdbcParameter() {
            return "?";
        }

        @Override
        public Object toJdbcValue(GeoPoint point, Connection con) throws SQLException {
            Struct sdoPoint = con.createStruct(
                    "MDSYS.SDO_POINT_TYPE",
                    new Object[]{point.getLon(), point.getLat(), null}
            );
            return con.createStruct(
                    "MDSYS.SDO_GEOMETRY",
                    new Object[]{2001, SRID, sdoPoint, null, null}
            );
        }

        @Override
        public void setNull(PreparedStatement stmt, int index) throws SQLException {
            stmt.setNull(index, java.sql.Types.STRUCT, "MDSYS.SDO_GEOMETRY");
        }

        @Override
        public Reader<GeoPoint> reader() {
            return ORACLE_READER;
        }
    };

    private static final Reader<GeoPoint> TEXT_READER = new Reader<GeoPoint>() {
        @Override
        public GeoPoint read(ResultSet rs, Context ctx) throws SQLException {
            String text = rs.getString(ctx.col());
            return text != null ? parseWkt(text) : null;
        }

        @Override
        public void skip(Context ctx) {
            ctx.col();
        }
    };

    private static final Reader<GeoPoint> MYSQL_READER = new Reader<GeoPoint>() {
        @Override
        public GeoPoint read(ResultSet rs, Context ctx) throws SQLException {
            byte[] bytes = (byte[]) rs.getObject(ctx.col());
            if (bytes == null) {
                return null;
            }
            if (bytes.length < 25) {
                throw new SQLException(
                        "Illegal MySQL geometry value, expected at least 25 bytes but got " + bytes.length
                );
            }
            ByteBuffer buffer = ByteBuffer.wrap(bytes).order(byteOrder(bytes[4]));
            int type = buffer.getInt(5);
            if (type != WKB_POINT) {
                throw new SQLException("Only point geometry is supported, but the WKB type is " + type);
            }
            return new GeoPoint(buffer.getDouble(9), buffer.getDouble(17));
        }

        @Override
        public void skip(Context ctx) {
            ctx.col();
        }
    };

    private static final Reader<GeoPoint> POSTGRES_READER = new Reader<GeoPoint>() {
        @Override
        public GeoPoint read(ResultSet rs, Context ctx) throws SQLException {
            Object raw = rs.getObject(ctx.col());
            if (raw == null) {
                return null;
            }
            byte[] bytes = decodeHex(raw.toString());
            if (bytes == null || bytes.length < 5) {
                throw new SQLException("Illegal PostGIS EWKB value: " + raw);
            }
            ByteBuffer buffer = ByteBuffer.wrap(bytes).order(byteOrder(bytes[0]));
            int rawType = buffer.getInt(1);
            if ((rawType & EWKB_TYPE_MASK) != WKB_POINT) {
                throw new SQLException("Only point geometry is supported, but the EWKB type is " + rawType);
            }
            int offset = (rawType & EWKB_SRID_FLAG) != 0 ? 9 : 5;
            if (bytes.length < offset + 16) {
                throw new SQLException("Illegal PostGIS EWKB value, too short: " + raw);
            }
            return new GeoPoint(buffer.getDouble(offset), buffer.getDouble(offset + 8));
        }

        @Override
        public void skip(Context ctx) {
            ctx.col();
        }
    };

    private static final Reader<GeoPoint> SQL_SERVER_READER = new Reader<GeoPoint>() {
        @Override
        public GeoPoint read(ResultSet rs, Context ctx) throws SQLException {
            String hex = rs.getString(ctx.col());
            if (hex == null) {
                return null;
            }
            byte[] bytes = decodeHex(hex.trim());
            if (bytes == null ||
                    bytes.length < 1 + SQL_SERVER_COORDINATE_BYTES ||
                    (bytes[0] & 0xFF) != SQL_SERVER_VERSION) {
                throw new SQLException("Illegal SQL Server spatial binary value: " + hex);
            }
            ByteBuffer buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN);
            int offset = bytes.length - SQL_SERVER_COORDINATE_BYTES;
            return new GeoPoint(buffer.getDouble(offset + 8), buffer.getDouble(offset));
        }

        @Override
        public void skip(Context ctx) {
            ctx.col();
        }
    };

    private static final Reader<GeoPoint> ORACLE_READER = new Reader<GeoPoint>() {
        @Override
        public GeoPoint read(ResultSet rs, Context ctx) throws SQLException {
            Object raw = rs.getObject(ctx.col());
            if (raw == null) {
                return null;
            }
            if (!(raw instanceof Struct)) {
                return parseWkt(raw.toString());
            }
            Struct struct = (Struct) raw;
            Object[] attrs = struct.getAttributes();
            Object point = attrs.length > 2 ? attrs[2] : null;
            if (point instanceof Struct) {
                Object[] xyz = ((Struct) point).getAttributes();
                return new GeoPoint(number(xyz[0]), number(xyz[1]));
            }
            Object ordinates = attrs.length > 4 ? attrs[4] : null;
            if (ordinates instanceof Array) {
                Object[] ord = (Object[]) ((Array) ordinates).getArray();
                if (ord.length >= 2) {
                    return new GeoPoint(number(ord[0]), number(ord[1]));
                }
            }
            throw new SQLException(
                    "Cannot read a point from \"" + struct.getSQLTypeName() + "\""
            );
        }

        @Override
        public void skip(Context ctx) {
            ctx.col();
        }
    };

    private static String wkt(GeoPoint point) {
        return "POINT (" + point.getLon() + " " + point.getLat() + ")";
    }

    private static GeoPoint parseWkt(String text) {
        String trimmed = text.trim();
        int open = trimmed.indexOf('(');
        int close = trimmed.lastIndexOf(')');
        if (open < 0 || close <= open) {
            throw new IllegalArgumentException("Illegal WKT point: " + text);
        }
        String[] parts = trimmed.substring(open + 1, close).trim().split("[\\s,]+");
        if (parts.length != 2) {
            throw new IllegalArgumentException("Illegal WKT point: " + text);
        }
        return new GeoPoint(Double.parseDouble(parts[0]), Double.parseDouble(parts[1]));
    }

    private static double number(Object value) {
        return ((Number) value).doubleValue();
    }

    private static ByteOrder byteOrder(byte flag) {
        return (flag & 0xFF) == 1 ? ByteOrder.LITTLE_ENDIAN : ByteOrder.BIG_ENDIAN;
    }

    private static byte[] decodeHex(String hex) {
        if (hex.length() % 2 != 0) {
            return null;
        }
        byte[] bytes = new byte[hex.length() / 2];
        for (int i = 0; i < bytes.length; i++) {
            int high = Character.digit(hex.charAt(i * 2), 16);
            int low = Character.digit(hex.charAt(i * 2 + 1), 16);
            if (high < 0 || low < 0) {
                return null;
            }
            bytes[i] = (byte) ((high << 4) | low);
        }
        return bytes;
    }
}
