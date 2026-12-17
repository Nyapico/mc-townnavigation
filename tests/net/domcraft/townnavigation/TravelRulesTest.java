package net.domcraft.townnavigation;

import java.util.*;

public final class TravelRulesTest {
    static int checks;
    static void check(boolean ok) { checks++; if (!ok) throw new AssertionError("check " + checks); }
    public static void main(String[] args) {
        UUID n = UUID.randomUUID(), other = UUID.randomUUID();
        check(TravelRules.membership(n,n,n));
        check(!TravelRules.membership(n,null,n));
        check(!TravelRules.membership(n,n,other));
        check(!TravelRules.membership(null,null,null));
        check(!TravelRules.costAccepted(null,0));
        check(TravelRules.costAccepted(0.0,0));
        check(TravelRules.costAccepted(3.125,3.125));
        check(!TravelRules.costAccepted(3.125,3.126));
        check(!TravelRules.costAccepted(Double.NaN,Double.NaN));
        check(!TravelRules.costAccepted(-1.0,-1));
        check(!TravelRules.costAccepted(Double.POSITIVE_INFINITY,Double.POSITIVE_INFINITY));
        check(TravelRules.page(9,0)==0);
        check(TravelRules.page(9,45)==0);
        check(TravelRules.page(9,46)==1);
        check(TravelRules.page(-1,46)==0);
        var entries = TravelRules.sorted(List.of(new TravelRules.Entry(n,"Z首都",true),
                new TravelRules.Entry(other,"B町",false),new TravelRules.Entry(UUID.randomUUID(),"A町",false)));
        check(entries.get(0).capital()); check(entries.get(1).name().equals("A町"));
        check(TravelRules.safeTownName("日本の町_二号"));
        check(!TravelRules.safeTownName("A\nspawn"));
        check(!TravelRules.safeTownName("A B"));
        check(!TravelRules.safeTownName("../x"));
        System.out.println("TravelRulesTest " + checks + " checks OK");
    }
}
