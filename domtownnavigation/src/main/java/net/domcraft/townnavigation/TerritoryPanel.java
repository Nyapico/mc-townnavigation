package net.domcraft.townnavigation;

import com.palmergames.bukkit.config.ConfigNodes;
import com.palmergames.bukkit.towny.TownySettings;
import com.palmergames.bukkit.towny.object.*;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.java.JavaPlugin;

import java.lang.reflect.Method;
import java.time.*;
import java.time.format.DateTimeFormatter;
import java.util.*;

/** All Towny reads occur in the menu's main-thread callback; no DB reads. */
final class TerritoryPanel {
    static List<String> lines(JavaPlugin owner,Town town) {
        List<String> lines=new ArrayList<>();
        int actual=town.getMaxTownBlocks(); // Actual total, including every installed event provider.
        int ratio=TownySettings.getTownBlockRatio(), population=eligible(town);
        int populationBlocks=ratio==0 ? TownySettings.getTownLevel(town).townBlockLimit() : population*ratio;
        int nationBlocks=TownySettings.getNationBonusBlocks(town);
        int beforeCap=populationBlocks+town.getBonusBlocks()+town.getPurchasedBlocks()+nationBlocks;
        int cap=TownySettings.getInt(ConfigNodes.CLAIMING_TOWN_BLOCK_LIMIT);
        int base=ratio!=0 && cap>0 ? Math.min(cap,beforeCap) : beforeCap;
        lines.add("取得済: "+town.getNumTownBlocks()+" / 上限: "+town.getMaxTownBlocksAsAString());
        lines.add("総上限はTownyの現在値。新規取得もTownyが判定");
        lines.add("名簿住民: "+town.getNumResidents()+" / 人口対象: "+population);
        lines.add(ratio==0 ? "町レベル基本: "+populationBlocks : "人口: "+population+"人 × "+ratio+" = "+populationBlocks);
        lines.add("管理bonus: +"+town.getBonusBlocks());
        lines.add("購入bonus: +"+town.getPurchasedBlocks());
        lines.add("国加算: +"+nationBlocks);
        if (ratio!=0 && cap>0) lines.add("Towny基本上限のcap調整: "+(base-beforeCap)+"（cap="+cap+"）");
        lines.add("人口が対象1人増えると: "+(ratio>0?"+"+ratio:"Towny町レベルで再計算"));
        Plugin bonus=owner.getServer().getPluginManager().getPlugin("TownActivityBonus");
        if (bonus!=null && bonus.isEnabled()) {
            try {
                Method read=bonus.getClass().getMethod("snapshot",UUID.class);
                Object snapshot=read.invoke(bonus,town.getUUID());
                if (snapshot==null) throw new ReflectiveOperationException("no snapshot");
                int activity=((Number)value(snapshot,"activityBonus")).intValue();
                int age=((Number)value(snapshot,"ageBonus")).intValue();
                long levels=((Number)value(snapshot,"levelSum")).longValue();
                long days=((Number)value(snapshot,"days")).longValue();
                String state=String.valueOf(value(snapshot,"cacheState"));
                long updated=((Number)value(snapshot,"lastSuccessOrAttemptAt")).longValue();
                lines.add("活動: +"+activity+" / 最高Lv合計: "+levels);
                lines.add("町年齢: +"+age+" / 建国から "+days+"日");
                lines.add("活動キャッシュ状態: "+stateLabel(state));
                boolean known=state.equals("READY") || state.equals("STALE");
                if (!known) lines.add("未取得・失敗時の活動0は実活動0の確定ではありません");
                lines.add("最終取得・試行: "+(updated<=0?"未取得":DateTimeFormatter.ofPattern("uuuu-MM-dd HH:mm:ss")
                        .withZone(ZoneId.of("Asia/Tokyo")).format(Instant.ofEpochMilli(updated))+" JST"));
                lines.add("その他連携: "+(actual-base-activity-age));
                // Only public configuration keys describing calculation rules are read; credentials are never accessed.
                if (bonus instanceof JavaPlugin jp) {
                    var cfg=jp.getConfig();
                    int divisor=Math.max(1,cfg.getInt("bonus.activity.level-divisor",10));
                    int activityMax=Math.max(0,cfg.getInt("bonus.activity.max",30));
                    int step=Math.max(1,cfg.getInt("bonus.age.days-per-step",30));
                    int blocks=Math.max(0,cfg.getInt("bonus.age.blocks-per-step",2));
                    int ageMax=Math.max(0,cfg.getInt("bonus.age.max",12));
                    lines.add(!known?"次の活動段階: 成功値の取得待ち":!cfg.getBoolean("bonus.activity.enabled",true)?"活動加算は無効":activity>=activityMax?"活動加算は上限":
                            "次の活動段階: 最高Lv合計あと "+(divisor-Math.floorMod(levels,divisor))+"（取得成功値基準）");
                    lines.add(!cfg.getBoolean("bonus.age.enabled",true)?"年齢加算は無効":age>=ageMax?"年齢加算は上限":
                            "次の年齢段階: あと "+(step-Math.floorMod(days,step))+"日で +"+Math.min(blocks,ageMax-age));
                }
            } catch (ReflectiveOperationException | ClassCastException e) {
                lines.add("活動・年齢: 公開読取API未提供または未取得");
                lines.add("活動0が確定した表示ではありません");
                lines.add("イベント加算（内訳未取得）: "+(actual-base));
            }
        } else {
            lines.add("TownActivityBonus: 無効または未搭載");
            lines.add("その他連携: "+(actual-base));
        }
        Nation nation=town.getNationOrNull();
        if (nation==null) lines.add("国未加盟。加盟後の加算は国のTowny段階で再計算");
        else {
            int metric=TownySettings.isNationLevelDeterminedByTownCount()?nation.getTowns().size():nation.getNumResidents();
            String unit=TownySettings.isNationLevelDeterminedByTownCount()?"町":"人";
            var next=TownySettings.getConfigNationLevel().entrySet().stream().filter(e->e.getKey()>metric)
                    .min(Map.Entry.comparingByKey());
            lines.add(next.map(e->"次の国段階: "+e.getKey()+unit+"（あと "+(e.getKey()-metric)+unit+"、基本国加算 "+e.getValue().townBlockLimitBonus()+"）")
                    .orElse("国は最高の設定段階"));
            if (TownySettings.getNationLevelModifier(nation)!=0) lines.add("国レベル補正あり。実効加算は上記Towny値を参照");
        }
        lines.add("領土の自動返却・保存値の変更は行いません");
        return lines;
    }
    private static Object value(Object snapshot,String name) throws ReflectiveOperationException {
        return snapshot.getClass().getMethod(name).invoke(snapshot);
    }
    private static String stateLabel(String state) {
        return switch (state) {
            case "READY" -> "取得済"; case "STALE" -> "期限切れ（更新待ち）";
            case "REFRESHING" -> "取得中"; case "FAILED" -> "取得失敗";
            case "UNFETCHED" -> "未取得"; case "DISABLED" -> "無効";
            case "ACTIVITY_UNAVAILABLE" -> "活動値を取得できない設定";
            default -> "利用不能";
        };
    }
    static int eligible(Town town) {
        if (!(TownySettings.isDeletingOldResidents() && TownySettings.isDeletingOldResidentsRemovingTownOnly()
                && TownySettings.isDeletingOldResidentsRemovingClaimCountOnly() && !TownySettings.isDeleteTownlessOnly()))
            return town.getNumResidents();
        long now=System.currentTimeMillis(), limit=TownySettings.getDeleteTime()*1000L;
        int count=0;
        for (Resident resident:town.getResidents()) {
            Player online=resident.getPlayer();
            if (resident.isNPC() || (online!=null && online.isOnline()) || now-resident.getLastOnline()<=limit) count++;
        }
        return count;
    }
}
