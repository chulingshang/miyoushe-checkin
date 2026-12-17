import com.example.miyoushecheckin.Recovery;
class RecoveryCheck {
    public static void main(String[] args) {
        for (String game : new String[]{"genshin", "star_rail", "zzz"}) {
            int step = game.equals("genshin") ? 480 : 360;
            int cap = game.equals("genshin") ? 200 : game.equals("zzz") ? 240 : 300;
            for (long t : new long[]{0, 1, 29, 30, 31, step+29, step+30, 864000}) {
                Recovery r = Recovery.Companion.at(game,cap-2,cap,step+30,t);
                if (r.getLeft()!=Math.max(0,step+30-t) || r.getValue()!=cap-(t<30?2:t<step+30?1:0)) throw new AssertionError(game+t);
            }
            if (Recovery.Companion.at(game,0,cap,-1,step).getValue()!=1 || Recovery.Companion.at(game,cap,cap,0,100).getLeft()!=0) throw new AssertionError(game);
        }
        System.out.println("30 recovery cases passed");
    }
}
