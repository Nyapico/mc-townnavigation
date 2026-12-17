package net.domcraft.townnavigation;

import com.palmergames.bukkit.towny.TownyAPI;
import com.palmergames.bukkit.towny.TownySettings;
import com.palmergames.bukkit.towny.event.TownSpawnEvent;
import com.palmergames.bukkit.towny.event.teleport.CancelledTownyTeleportEvent;
import com.palmergames.bukkit.towny.event.teleport.SuccessfulTownyTeleportEvent;
import com.palmergames.bukkit.towny.confirmations.Confirmation;
import com.palmergames.bukkit.towny.confirmations.ConfirmationHandler;
import com.palmergames.bukkit.towny.confirmations.event.ConfirmationSendEvent;
import com.palmergames.bukkit.towny.confirmations.event.ConfirmationCancelEvent;
import com.palmergames.bukkit.towny.confirmations.event.ConfirmationConfirmEvent;
import com.palmergames.bukkit.towny.object.*;
import org.bukkit.*;
import org.bukkit.command.*;
import org.bukkit.entity.Player;
import org.bukkit.event.*;
import org.bukkit.event.inventory.*;
import org.bukkit.event.player.*;
import org.bukkit.inventory.*;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.java.JavaPlugin;

import java.nio.file.*;
import java.security.MessageDigest;
import java.math.BigDecimal;
import java.util.*;

/** Read-only Towny menus. Towny remains the sole charge and teleport authority. */
public final class DomTownNavigationPlugin extends JavaPlugin implements Listener, CommandExecutor {
    private static final String GUI_SHA = "cfbd8de6f6a1e9622ae93da16dd64ead2214a0e5fd73f0ad7a7fddd06b744d5a";
    private static final String TOWNY_SHA = "c8d7d59984eaf2606fce4192e860f7f969f3384e5a51b26b97225efbbe747c70";
    private NamespacedKey actionKey, nonceKey;
    private final Map<UUID, Menu> menus = new HashMap<>();
    private final Map<UUID, Attempt> attempts = new HashMap<>();
    private final Map<UUID, List<Attempt>> retiredGuards = new HashMap<>();
    private boolean travelSupported, guiSupported;
    private final Set<String> warnings = new HashSet<>();

    private static final class Menu implements InventoryHolder {
        final UUID owner, nonce = UUID.randomUUID();
        final Map<Integer, Runnable> actions = new HashMap<>();
        Inventory inventory; boolean consumed;
        Menu(UUID owner) { this.owner = owner; }
        public Inventory getInventory() { return inventory; }
    }
    private static final class Attempt {
        final UUID actor, town, nation;
        long expires;
        Double expected;
        boolean issued, inflight, revoked;
        Location destination;
        Confirmation confirmation;
        TownSpawnEvent acceptedEvent;
        Attempt(UUID actor, UUID town, UUID nation, long expires) {
            this.actor=actor; this.town=town; this.nation=nation; this.expires=expires;
        }
    }
    @Override public void onEnable() {
        saveDefaultConfig();
        actionKey = new NamespacedKey(this,"action"); nonceKey = new NamespacedKey(this,"nonce");
        Plugin towny = getServer().getPluginManager().getPlugin("Towny");
        travelSupported = matches(towny,"0.103.2.0",TOWNY_SHA);
        guiSupported = matches(getServer().getPluginManager().getPlugin("TownyGUI"),"0.1.1",GUI_SHA);
        if (!travelSupported) warn("Towny版/SHAが未対応のため移動は停止しています");
        if (!guiSupported) warn("TownyGUI版/SHAが未対応です。/domtownnavを利用してください");
        getServer().getPluginManager().registerEvents(this,this);
        Objects.requireNonNull(getCommand("domtownnav")).setExecutor(this);
    }
    @Override public void onDisable() { menus.clear(); attempts.clear(); retiredGuards.clear(); }
    private boolean matches(Plugin plugin,String version,String expected) {
        if (plugin==null || !plugin.isEnabled() || !version.equals(plugin.getDescription().getVersion())) return false;
        try {
            Path file=Path.of(plugin.getClass().getProtectionDomain().getCodeSource().getLocation().toURI());
            // Paper may load its remapped copy; verify the corresponding original installed JAR.
            if (file.getParent()!=null && file.getParent().getFileName().toString().equals(".paper-remapped"))
                file=plugin.getDataFolder().toPath().getParent().resolve(file.getFileName());
            try (var stream=Files.newInputStream(file)) {
                MessageDigest digest=MessageDigest.getInstance("SHA-256");
                byte[] block=new byte[8192]; int n;
                while ((n=stream.read(block))!=-1) digest.update(block,0,n);
                return expected.equals(HexFormat.of().formatHex(digest.digest()));
            }
        } catch (Exception e) { warn("依存JARのSHA照合失敗: " + plugin.getName()); return false; }
    }
    private void warn(String message) { if (warnings.add(message)) getLogger().warning(message); }
    @Override public boolean onCommand(CommandSender sender,Command command,String label,String[] args) {
        if (args.length>0 && "adminclear".equalsIgnoreCase(args[0])) {
            if (!sender.hasPermission("domtownnavigation.admin")) { sender.sendMessage("管理権限がありません"); return true; }
            if (args.length!=2) { sender.sendMessage("/domtownnav adminclear <プレイヤー名またはUUID>"); return true; }
            UUID actor;
            Player online=getServer().getPlayerExact(args[1]);
            try { actor=online!=null?online.getUniqueId():UUID.fromString(args[1]); }
            catch (IllegalArgumentException e) { sender.sendMessage("オンラインの名前またはUUIDを指定してください"); return true; }
            Attempt a=attempts.remove(actor);
            if (a==null) { sender.sendMessage("GUIの保留要求はありません"); return true; }
            a.revoked=true;
            // Preserve membership checks for a previously accepted delayed TP after releasing the GUI lock.
            if (a.inflight) retiredGuards.computeIfAbsent(actor,id->new ArrayList<>()).add(a);
            getLogger().warning("管理者がGUI保留を解除: actor="+actor+" town="+a.town+" issued="+a.issued+" inflight="+a.inflight);
            sender.sendMessage("GUI保留を解除しました。Townyの課金・待機は変更していません。本人の正規Towny操作で結果を確認してください");
            if (online!=null) online.sendMessage("管理者がGUI保留を解除しました。Townyの移動・料金結果を確認してから操作してください");
            return true;
        }
        if (!(sender instanceof Player p)) { sender.sendMessage("ゲーム内で利用してください"); return true; }
        if (!p.hasPermission("domtownnavigation.use")) { p.sendMessage("権限がありません"); return true; }
        if (args.length>0 && "clear".equalsIgnoreCase(args[0])) {
            Attempt a=attempts.get(p.getUniqueId());
            if (a!=null && a.inflight) p.sendMessage("Townyの正規確認・待機を取り消してください。進行中の移動はここでは再実行しません");
            else {
                // Keep a revoked guard for an asynchronous event that may still arrive.
                if (a!=null) a.revoked=true;
                p.sendMessage("GUIの確認を解除しました。遅れて届く移動要求は中止します");
            }
        } else if (args.length>0 && "territory".equalsIgnoreCase(args[0])) territory(p); else travel(p,0);
        return true;
    }
    @EventHandler(priority=EventPriority.HIGHEST, ignoreCancelled=true)
    public void open(InventoryOpenEvent event) {
        if (!(event.getPlayer() instanceof Player p) || !guiSupported || !getConfig().getBoolean("townygui-integration",true)) return;
        Inventory inv=event.getInventory(); InventoryHolder holder=inv.getHolder();
        Plugin gui=getServer().getPluginManager().getPlugin("TownyGUI");
        if (holder==null || gui==null || holder.getClass().getClassLoader()!=gui.getClass().getClassLoader()
                || !holder.getClass().getName().equals("jp.kouki.townygui.gui.MenuHolder")) return;
        try {
            Object context=holder.getClass().getMethod("context").invoke(holder);
            Object type=context.getClass().getMethod("type").invoke(context);
            String kind=((Enum<?>)type).name();
            if (kind.equals("MAIN") && inv.getSize()==45 && getConfig().getBoolean("travel-enabled",true))
                inject(p,inv,getConfig().getInt("main-travel-slot",33),"同じ国の町",Material.ENDER_PEARL,()->travel(p,0));
            if (kind.equals("TOWN") && inv.getSize()==54 && getConfig().getBoolean("territory-enabled",true))
                inject(p,inv,getConfig().getInt("town-territory-slot",30),"領土上限の内訳",Material.MAP,()->territory(p));
        } catch (ReflectiveOperationException | ClassCastException e) { warn("TownyGUI公開Holderの照合失敗。/domtownnavを利用してください"); }
    }
    private void inject(Player p,Inventory inventory,int slot,String label,Material material,Runnable action) {
        if (slot<0 || slot>=inventory.getSize()) { warn("入口枠が範囲外: " + slot); return; }
        ItemStack old=inventory.getItem(slot);
        if (old!=null && !old.getType().isAir()
                && !(old.getType().name().endsWith("STAINED_GLASS_PANE") && old.getItemMeta().getPersistentDataContainer().isEmpty())) {
            warn("入口枠が競合しています: " + slot + "。/domtownnavを利用してください"); return;
        }
        Menu menu=new Menu(p.getUniqueId()); menu.inventory=inventory;
        menu.actions.put(slot,action); menus.put(p.getUniqueId(),menu);
        inventory.setItem(slot,item(menu,label,material,List.of("クリックして開く")));
    }
    private Menu menu(Player p,int size,String title) {
        Menu menu=new Menu(p.getUniqueId()); menu.inventory=Bukkit.createInventory(menu,size,title);
        return menu;
    }
    private ItemStack item(Menu menu,String label,Material type,List<String> lore) {
        ItemStack item=new ItemStack(type); ItemMeta meta=item.getItemMeta();
        meta.setDisplayName(ChatColor.AQUA+label); meta.setLore(lore.stream().map(x->ChatColor.GRAY+x).toList());
        meta.getPersistentDataContainer().set(actionKey,PersistentDataType.STRING,"menu");
        meta.getPersistentDataContainer().set(nonceKey,PersistentDataType.STRING,menu.nonce.toString());
        item.setItemMeta(meta); return item;
    }
    private void button(Menu menu,int slot,String label,Material material,List<String> lore,Runnable action) {
        menu.inventory.setItem(slot,item(menu,label,material,lore)); if (action!=null) menu.actions.put(slot,action);
    }
    private void show(Player p,Menu menu) { p.openInventory(menu.inventory); menus.put(p.getUniqueId(),menu); }
    @EventHandler(priority=EventPriority.HIGHEST)
    public void click(InventoryClickEvent event) {
        if (!(event.getWhoClicked() instanceof Player p)) return;
        Inventory top=event.getView().getTopInventory(); Menu menu=menus.get(p.getUniqueId());
        boolean own=top.getHolder() instanceof Menu;
        if (own) event.setCancelled(true);
        if (menu==null || menu.inventory!=top || !menu.owner.equals(p.getUniqueId())) return;
        if (event.getRawSlot()<0 || event.getRawSlot()>=top.getSize()) return;
        ItemStack item=top.getItem(event.getRawSlot());
        if (item==null || !item.hasItemMeta() || !menu.nonce.toString().equals(item.getItemMeta()
                .getPersistentDataContainer().get(nonceKey,PersistentDataType.STRING))) return;
        event.setCancelled(true);
        if (!event.getClick().isLeftClick() && !event.getClick().isRightClick()) return;
        Runnable action=menu.actions.get(event.getRawSlot());
        if (action==null || menu.consumed || !p.hasPermission("domtownnavigation.use")) return;
        menu.consumed=true;
        Bukkit.getScheduler().runTask(this,()-> {
            if (p.isOnline() && p.getOpenInventory().getTopInventory()==top && menus.get(p.getUniqueId())==menu) action.run();
        });
    }
    @EventHandler(priority=EventPriority.HIGHEST)
    public void drag(InventoryDragEvent event) {
        if (event.getView().getTopInventory().getHolder() instanceof Menu) event.setCancelled(true);
    }
    @EventHandler public void close(InventoryCloseEvent event) {
        Menu menu=menus.get(event.getPlayer().getUniqueId());
        if (menu!=null && menu.inventory==event.getInventory()) menus.remove(event.getPlayer().getUniqueId());
    }
    private Nation nation(Player p) { Resident r=TownyAPI.getInstance().getResident(p); return r==null?null:r.getNationOrNull(); }
    private Town target(Player p,Attempt a) {
        Town t=TownyAPI.getInstance().getTown(a.town); Nation n=nation(p);
        return t!=null && TravelRules.membership(a.nation,n==null?null:n.getUUID(),
                t.getNationOrNull()==null?null:t.getNationOrNull().getUUID()) ? t : null;
    }
    private void travel(Player p,int requestedPage) {
        if (!getConfig().getBoolean("travel-enabled",true) || !travelSupported) { p.sendMessage("町移動は現在利用できません"); return; }
        Nation nation=nation(p);
        if (nation==null) { p.sendMessage("国に所属していません"); return; }
        UUID nationId=nation.getUUID(); Town capital=nation.getCapital();
        List<TravelRules.Entry> entries=TravelRules.sorted(nation.getTowns().stream().map(t->new TravelRules.Entry(t.getUUID(),t.getName(),t.equals(capital))).toList());
        int page=TravelRules.page(requestedPage,entries.size());
        Menu menu=menu(p,54,"同じ国の町 " +(page+1)+"/"+(TravelRules.page(Integer.MAX_VALUE,entries.size())+1));
        for (int i=page*45;i<Math.min(entries.size(),(page+1)*45);i++) {
            var entry=entries.get(i); Town town=TownyAPI.getInstance().getTown(entry.id()); if (town==null) continue;
            long online=town.getResidents().stream().filter(r->{ Player player=r.getPlayer(); return player!=null && player.isOnline(); }).count();
            button(menu,i-page*45,(entry.capital()?"★ 首都 ":"")+entry.name(),Material.ENDER_PEARL,
                    List.of("Mainのオンライン住民: "+online+"人","料金: 未確認（選択時に正規料金を確認）",
                            "共通設定の参考額: "+money(TownySettings.getSpawnTravelCost()),"追加手数料: 0","移動条件はTownyが判定"),
                    ()->request(p,entry.id(),nationId));
        }
        if (page>0) button(menu,45,"前のページ",Material.ARROW,List.of(),()->travel(p,page-1));
        if ((page+1)*45<entries.size()) button(menu,53,"次のページ",Material.ARROW,List.of(),()->travel(p,page+1));
        button(menu,49,"戻る",Material.OAK_DOOR,List.of(),()->back(p));
        button(menu,50,"更新",Material.CLOCK,List.of(),()->travel(p,page)); show(p,menu);
    }
    private long expiry() { return System.currentTimeMillis()+Math.max(10,Math.min(300,getConfig().getInt("confirmation-seconds",60)))*1000L; }
    private void request(Player p,UUID town,UUID nation) {
        Attempt previous=attempts.get(p.getUniqueId());
        if (previous!=null && !previous.revoked && (previous.issued || previous.inflight)) { p.sendMessage("Townyの移動確認・待機が進行中です。正規の取消または移動完了を待ってください"); return; }
        Attempt a=new Attempt(p.getUniqueId(),town,nation,expiry());
        if (target(p,a)==null) { p.sendMessage("所属国または移動先が変更されました。一覧を更新してください"); travel(p,0); return; }
        attempts.put(p.getUniqueId(),a); dispatch(p,a);
    }
    private void dispatch(Player p,Attempt a) {
        Town town=target(p,a); PluginCommand command=getServer().getPluginCommand("towny:town");
        if (town==null || command==null || !command.getPlugin().getName().equals("Towny") || !TravelRules.safeTownName(town.getName())) {
            attempts.remove(p.getUniqueId(),a); p.sendMessage("移動先または正規Townyコマンドを確認できません"); return;
        }
        if (System.currentTimeMillis()>a.expires) { attempts.remove(p.getUniqueId(),a); p.sendMessage("確認期限が切れました。一覧から選び直してください"); return; }
        a.issued=true; p.closeInventory();
        p.performCommand("towny:town spawn "+town.getName());
        // Towny may resolve the spawn asynchronously. Do not automatically repeat an uncertain request.
        Bukkit.getScheduler().runTaskLater(this,()-> {
            if (attempts.get(p.getUniqueId())!=a || !p.isOnline()) return;
            if (a.issued && !a.inflight) {
                p.sendMessage("Townyの移動結果を待っています。失敗した場合は /domtownnav clear で確認を解除できます。正規Towny操作も利用できます");
            } else if (a.inflight) {
                Resident resident=TownyAPI.getInstance().getResident(p);
                if ((resident==null || !resident.hasRequestedTeleport()) && !ConfirmationHandler.hasConfirmation(p)) {
                    p.sendMessage("Townyの移動結果を確認できません。料金と移動結果を確認し、管理者にGUI保留解除を依頼してください。正規Towny操作は利用できます");
                    getLogger().warning("Towny移動結果不明（自動再試行なし）: actor="+a.actor+" town="+a.town+" expectedCost="+a.expected+"。残高不足のpayTo=false/非同期TP結果未到着を照合しadminclearで解除");
                }
            }
        },100L);
    }
    @EventHandler(priority=EventPriority.HIGHEST)
    public void spawn(TownSpawnEvent event) {
        Player p=event.getPlayer(); Attempt a=attempts.get(p.getUniqueId());
        if (a==null || !a.issued) return;
        if (a.inflight) return; // Subsequent native Towny operations retain their normal authority.
        Town to=event.getToTown();
        if (to==null || !to.getUUID().equals(a.town)) {
            // During our issued command, never allow an unexpected destination to bypass confirmation.
            event.setCancelled(true); event.setCancelMessage("移動先を再照合できませんでした"); a.issued=false; return;
        }
        if (event.isCancelled()) { a.issued=false; return; }
        if (a.revoked || !p.isOnline() || target(p,a)==null || System.currentTimeMillis()>a.expires || !Double.isFinite(event.getCost()) || event.getCost()<0) {
            event.setCancelled(true); event.setCancelMessage("所属国・移動先・確認期限を再確認してください"); a.issued=false; return;
        }
        if (!TravelRules.costAccepted(a.expected,event.getCost())) {
            event.setCancelled(true); event.setCancelMessage("GUIで移動料金を確認してください（追加手数料0）");
            a.expected=event.getCost(); a.issued=false; a.expires=expiry();
            Bukkit.getScheduler().runTask(this,()-> { if (p.isOnline() && attempts.get(p.getUniqueId())==a) confirmation(p,a); });
        } else { a.inflight=true; a.destination=event.getTo().clone(); a.acceptedEvent=event; }
    }
    private void confirmation(Player p,Attempt a) {
        Town town=target(p,a);
        if (town==null || a.expected==null) { p.sendMessage("所属国または移動先が変更されました"); return; }
        Menu menu=menu(p,27,"移動料金の確認");
        button(menu,11,"確認して移動: "+town.getName(),Material.LIME_WOOL,
                List.of("正規Towny料金: "+money(a.expected),"追加手数料: 0","料金変更時は再確認","Townyの待機・確認・制限が適用されます"),
                ()->{ if (attempts.get(p.getUniqueId())==a && !a.issued && !a.inflight) dispatch(p,a); });
        button(menu,15,"やめる",Material.RED_WOOL,List.of(),()-> { attempts.remove(p.getUniqueId(),a); travel(p,0); }); show(p,menu);
    }
    @EventHandler(priority=EventPriority.HIGHEST,ignoreCancelled=true)
    public void teleport(PlayerTeleportEvent event) {
        List<Attempt> guards=new ArrayList<>(retiredGuards.getOrDefault(event.getPlayer().getUniqueId(),List.of()));
        Attempt active=attempts.get(event.getPlayer().getUniqueId()); if (active!=null) guards.add(active);
        for (Attempt a:guards) {
            if (!a.inflight || !sameLocation(a.destination,event.getTo())) continue;
            if (target(event.getPlayer(),a)==null) {
                event.setCancelled(true); event.getPlayer().sendMessage("所属国または移動先が変更されたため移動を中止しました"); return;
            }
        }
    }
    private boolean sameLocation(Location a,Location b) {
        return a!=null && b!=null && Objects.equals(a.getWorld(),b.getWorld()) && a.distanceSquared(b)<0.01;
    }
    @EventHandler public void cancelled(CancelledTownyTeleportEvent event) {
        Attempt a=attempts.get(event.getResident().getUUID());
        if (a!=null && a.inflight && sameLocation(a.destination,event.getLocation())) attempts.remove(a.actor,a);
        clearRetired(event.getResident().getUUID(),event.getLocation());
    }
    @EventHandler(priority=EventPriority.MONITOR)
    public void confirmationSent(ConfirmationSendEvent event) {
        if (!(event.getSender() instanceof Player p)) return;
        Attempt a=attempts.get(p.getUniqueId());
        if (a==null || !a.inflight || a.confirmation!=null) return;
        if (!"msg_spawn_warn".equals(event.getConfirmation().getTitle().key())) return;
        if (event.isCancelled()) { a.issued=false; a.inflight=false; }
        else a.confirmation=event.getConfirmation();
    }
    @EventHandler public void confirmationCancelled(ConfirmationCancelEvent event) {
        if (!(event.getSender() instanceof Player p)) return;
        Attempt a=attempts.get(p.getUniqueId());
        if (a!=null && a.confirmation==event.getConfirmation()) attempts.remove(p.getUniqueId(),a);
    }
    @EventHandler(priority=EventPriority.HIGHEST,ignoreCancelled=true)
    public void confirmationConfirmed(ConfirmationConfirmEvent event) {
        if (!(event.getSender() instanceof Player p)) return;
        Attempt a=attempts.get(p.getUniqueId());
        if (a==null || a.confirmation!=event.getConfirmation()) return;
        if (target(p,a)==null || System.currentTimeMillis()>a.expires) {
            event.setCancelled(true); event.setCancelMessage("所属国・移動先またはGUI確認期限が変わりました。選び直してください");
            attempts.remove(p.getUniqueId(),a);
        }
    }
    @EventHandler(priority=EventPriority.MONITOR)
    public void spawnResult(TownSpawnEvent event) {
        Attempt a=attempts.get(event.getPlayer().getUniqueId());
        if (a!=null && event==a.acceptedEvent && event.isCancelled() && a.inflight) { a.inflight=false; a.issued=false; }
    }
    @EventHandler public void succeeded(SuccessfulTownyTeleportEvent event) {
        Attempt a=attempts.get(event.getResident().getUUID());
        if (a!=null && a.inflight && sameLocation(a.destination,event.getTeleportLocation())) attempts.remove(a.actor,a);
        clearRetired(event.getResident().getUUID(),event.getTeleportLocation());
    }
    private void clearRetired(UUID actor,Location destination) {
        List<Attempt> guards=retiredGuards.get(actor);
        if (guards!=null) { guards.removeIf(a->sameLocation(a.destination,destination)); if (guards.isEmpty()) retiredGuards.remove(actor); }
    }
    @EventHandler public void quit(PlayerQuitEvent event) {
        menus.remove(event.getPlayer().getUniqueId());
        Attempt a=attempts.get(event.getPlayer().getUniqueId());
        if (a!=null && !a.inflight) a.revoked=true;
    }
    private void back(Player p) {
        PluginCommand command=getServer().getPluginCommand("townygui:townygui");
        if (command!=null && command.getPlugin().getName().equals("TownyGUI")) p.performCommand("townygui:townygui"); else p.closeInventory();
    }
    static String money(double cost) { return Double.isFinite(cost) ? BigDecimal.valueOf(cost).stripTrailingZeros().toPlainString()+"円" : "未確認"; }
    private void territory(Player p) {
        if (!getConfig().getBoolean("territory-enabled",true)) return;
        Town town=TownyAPI.getInstance().getTown(p);
        if (town==null) { p.sendMessage("町に所属していません"); return; }
        Menu menu=menu(p,54,"領土上限の内訳");
        List<String> lines=TerritoryPanel.lines(this,town);
        for (int start=0;start<lines.size();start+=8) {
            int end=Math.min(lines.size(),start+8);
            button(menu,10+(start/8)*2,"領土内訳 "+(start/8+1),Material.MAP,lines.subList(start,end),null);
        }
        button(menu,49,"戻る",Material.OAK_DOOR,List.of(),()->back(p));
        button(menu,50,"更新",Material.CLOCK,List.of(),()->territory(p)); show(p,menu);
    }
}
