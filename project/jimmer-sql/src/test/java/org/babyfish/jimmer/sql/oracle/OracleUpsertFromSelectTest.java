package org.babyfish.jimmer.sql.oracle;

import org.babyfish.jimmer.sql.JSqlClient;
import org.babyfish.jimmer.sql.common.AbstractMutationTest;
import org.babyfish.jimmer.sql.common.NativeDatabases;
import org.babyfish.jimmer.sql.dialect.OracleDialect;
import org.babyfish.jimmer.sql.model.BookStoreTable;
import org.babyfish.jimmer.sql.runtime.ScalarProvider;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.List;

/**
 * Oracle 的 upsert —— 走原生 {@code MERGE}
 *
 * <p>覆盖：{@code forceNative()} 之后发出的是**一条 MERGE**（不是物化计划的「先查后写」），
 * 并且这条 MERGE 在真实 Oracle 实例上能执行成功、命中行时库侧自增。</p>
 */
public class OracleUpsertFromSelectTest extends AbstractMutationTest {

    @BeforeAll
    public static void beforeAll() {
        NativeDatabases.assumeOracleDatabase();
    }

    @Test
    public void testUpsertMatchedWithNativeMerge() {
        BookStoreTable store = BookStoreTable.$;
        // 🚩 source 的根表必须是**独立实例** —— 用目标那张表实例会让别名作用域里
        //    同一张表出现两次 ⇒ 更新表达式里的目标别名被 source 的覆盖（生成非法 SQL）
        BookStoreTable sourceRoot = new BookStoreTable();
        JSqlClient sqlClient = getSqlClient(it -> it.setDialect(new OracleDialect()));
        BookStoreTable source = sqlClient
                .createBaseQuery(sourceRoot)
                .where(sourceRoot.name().eq("MANNING"))
                .select(sourceRoot)
                .asBaseTable();
        executeAndExpectRowCount(
                NativeDatabases.ORACLE_DATA_SOURCE,
                sqlClient
                        .createUpsert(store, source)
                        .key(store.id(), source.id())
                        .merge(store.version(), source.version(), store.version().plus(1))
                        .forceNative(),
                ctx -> {
                    ctx.statement(it -> {
                        it.sql(
                                "merge into BOOK_STORE tb_2_ " +
                                        "using (select tb_1_.ID c1, tb_1_.VERSION c2 " +
                                        "from BOOK_STORE tb_1_ where tb_1_.NAME = ?) tb_1_ " +
                                        "on (tb_2_.ID = tb_1_.c1) " +
                                        "when matched then update set tb_2_.VERSION = tb_2_.VERSION + ? " +
                                        "when not matched then insert(ID, VERSION) " +
                                        "values(tb_1_.c1, tb_1_.c2)"
                        );
                        it.variables("MANNING", 1);
                    });
                    ctx.rowCount(1);
                }
        );
    }

    /**
     * returning 取回的值必须就是库里改完后的最新值 —— 不只是「影响了几行」。
     *
     * <p>⚠️ Oracle 的 MERGE 支持 {@code RETURNING … INTO :绑定变量}，但**不是结果集**
     * （Jimmer 的 returning 读的是 {@code ResultSet}）⇒ 带 returning 时本渲染器
     * 主动退回物化计划（先查后写）。所以这条用例验的是**值**对，不是「一条 SQL」。</p>
     */
    @Test
    public void testReturningMatchesDatabase() {
        BookStoreTable store = BookStoreTable.$;
        BookStoreTable sourceRoot = new BookStoreTable();
        JSqlClient sqlClient = getSqlClient(it -> it
                .setDialect(new OracleDialect())
                .addScalarProvider(ScalarProvider.uuidByString()));
        BookStoreTable source = sqlClient
                .createBaseQuery(sourceRoot)
                .where(sourceRoot.name().eq("MANNING"))
                .select(sourceRoot)
                .asBaseTable();
        jdbc(NativeDatabases.ORACLE_DATA_SOURCE, true, con -> {
            List<Integer> rows = sqlClient
                    .createUpsert(store, source)
                    .key(store.id(), source.id())
                    .merge(store.version(), source.version(), store.version().plus(1))
                    .forceNative()
                    .returning(store.version())
                    .execute(con);
            Assertions.assertEquals(1, rows.size(), "应回传一行");
            int inDb;
            try (PreparedStatement ps = con.prepareStatement(
                    "select VERSION from BOOK_STORE where NAME = ?")) {
                ps.setString(1, "MANNING");
                try (ResultSet rs = ps.executeQuery()) {
                    Assertions.assertTrue(rs.next(), "MANNING 行应存在");
                    inDb = rs.getInt(1);
                }
            }
            Assertions.assertEquals(
                    inDb,
                    rows.get(0),
                    "returning 取回的值必须是库里改完后的最新值"
            );
        });
    }
}
