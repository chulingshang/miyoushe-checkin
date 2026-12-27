import com.example.miyoushecheckin.core.MysApi;
import com.example.miyoushecheckin.core.RewardLogic;
import java.util.*;

public class RewardLogicTest {
    static MysApi.Award a(String n, int c) { return new MysApi.Award(n, c); }

    public static void main(String[] args) {
        List<MysApi.Award> table = Arrays.asList(a("A", 3), a("B", 5000), a("C", 20));
        if (RewardLogic.INSTANCE.fromTable(table, null) != null) throw new AssertionError("null day");
        if (RewardLogic.INSTANCE.fromTable(table, 0) != null) throw new AssertionError("day 0");
        if (RewardLogic.INSTANCE.fromTable(table, -3) != null) throw new AssertionError("negative");
        if (RewardLogic.INSTANCE.fromTable(table, 4) != null) throw new AssertionError("overflow must not clamp");
        if (RewardLogic.INSTANCE.fromTable(null, 2) != null) throw new AssertionError("empty table");
        if (!"A ×3".equals(RewardLogic.INSTANCE.fromTable(table, 1))) throw new AssertionError("day1");
        if (!"B ×5000".equals(RewardLogic.INSTANCE.fromTable(table, 2))) throw new AssertionError("day2");
        if (!"C ×20".equals(RewardLogic.INSTANCE.fromTable(table, 3))) throw new AssertionError("day3");
        List<MysApi.Award> withHole = Arrays.asList(a("A", 3), a("", -1), a("C", 20));
        if (RewardLogic.INSTANCE.fromTable(withHole, 2) != null) throw new AssertionError("hole must be unknown");
        if (!"C ×20".equals(RewardLogic.INSTANCE.fromTable(withHole, 3))) throw new AssertionError("hole shifted index");
        if (RewardLogic.INSTANCE.fromResponse(new org.json.JSONObject()) != null) throw new AssertionError("no awards");
        if (RewardLogic.INSTANCE.fromResponse(null) != null) throw new AssertionError("null data");
        String R = RewardLogic.SOURCE_RESPONSE, T = RewardLogic.SOURCE_TABLE, U = RewardLogic.SOURCE_UNKNOWN;
        if (!RewardLogic.INSTANCE.shouldReplace(U, R)) throw new AssertionError("unknown->response");
        if (!RewardLogic.INSTANCE.shouldReplace(T, R)) throw new AssertionError("table->response");
        if (RewardLogic.INSTANCE.shouldReplace(R, T)) throw new AssertionError("response->table must keep");
        if (RewardLogic.INSTANCE.shouldReplace(R, U)) throw new AssertionError("response->unknown must keep");
        if (RewardLogic.INSTANCE.shouldReplace(T, U)) throw new AssertionError("table->unknown must keep");
        if (!RewardLogic.INSTANCE.shouldReplace(U, T)) throw new AssertionError("unknown->table");
        System.out.println("RewardLogic 18 cases passed");
    }
}