package org.ffpr.android;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;

import java.util.HashMap;
import java.util.Map;

/** The little drawings of the guide, one letter for each square. All of them are our own. */
final class GuideArt {
    private static final String INKS = "nkmdAusSgWRGLqBbwtM";
    private static final int[] COLORS = { 0x0a0e44, 0x060930, 0x26357e, 0x4a5fbc, 0x6fdc7e, 0x70acff, 0x7489d8, 0xaebbec, 0xb9812c,
            0xdce3fa, 0xff6860, 0xffd66e, 0xfff0be, 0xc9862f, 0xa5622e, 0x6e3b1c, 0xffffff, 0x8296d6, 0x2e3f9a };

    static final String CHEST = """
            ..nnnnnnnnnnnn..
            .nLGGGGGGGGGGLn.
            nLGBBBBBBBBBBGqn
            nGBBBBBBBBBBBBqn
            nGbbbbbbbbbbbbqn
            nGGGGGnnnnGGGGqn
            nnnnnnnLLnnnnnnn
            nGGGGGnGqnGGGGqn
            nGBBBBnnnnBBBBqn
            nGBBBBBBBBBBBBqn
            nGbbbbbbbbbbbbqn
            nqqqqqqqqqqqqqGn
            nnnnnnnnnnnnnnnn""";
    static final String OPENED = """
            ...tttttttttt...
            ..tMMMMMMMMMMt..
            .tMnnnnnnnnnnMt.
            .tnnnnnnnnnnnnt.
            ttnnnnnnnnnnnntt
            tnnnnnnnnnnnnnnt
            tttttttttttttttt
            tMMMMMtnntMMMMMt
            tMMMMMMttMMMMMMt
            tMMMMMMMMMMMMMMt
            tMMMMMMMMMMMMMMt
            tMMMMMMMMMMMMMMt
            tttttttttttttttt""";
    /** A chest that was not opened in time: the closed one without its colours. */
    static final String MISSED = CHEST.replace('G', 'S').replace('q', 't').replace('L', 'w').replace('B', 'n').replace('b', 'n');
    static final String FOE = """
            ...k........k...
            ..ksk......ksk..
            .kssk.kkkk.kssk.
            .kssskssssksssk.
            ..kssssssssssk..
            .kssssssssssssk.
            .ksGGsssssGGssk.
            .kssGGsssGGsssk.
            .kssssssssssssk.
            kssssssssssssssk
            kssksssssssskssk
            kskksskssksskksk
            .k.kskksskksk.k.
            ....k..kk..k....""";
    static final String SEA_FOE = """
            .....k....k.........
            ....kdk..kdk........
            ....kddkkddk........
            ...kssssssssk.......
            ..ksGGssssGGsk.kk...
            ..kssGGssGGsskkssk..
            ..kssssssssssksddsk.
            .kkssssssssssssddssk
            kuuussssssssuussssuk
            kuWWuuWWuuWWuuWWuuWk
            kuuuuuuuuuuuuuuuuuuk
            .kuuWWuuuWWuuuWWuuk.
            ..kuuuuuuuuuuuuuuk..
            ...kkkkkkkkkkkkkk...""";
    static final String BOOK = """
            ........kkk....
            .kkkkkkkGGGkk..
            kSWWWWWWGGGWSk.
            kSWWWWWWGGGWSk.
            kSWssssWGGGWSk.
            kSWWWWWWGGGWSk.
            kSWssssWGGGWSk.
            kSWWWWWWGGGWSk.
            kSWWWWWWGkGWSk.
            kSWWWWWWWWWWSk.
            kSWWWWWWWWWWSk.
            kSSSSSSSSSSSSk.
            kssssssssssssk.
            .kkkkkkkkkkkk..
            ...............""";
    static final String FLAG = """
            ..k........
            .kSkkkkkk..
            .kSLLLLLLk.
            .kSGGGGGGk.
            .kSGGGGGGk.
            .kSGGGGGGk.
            .kSGGGGGgk.
            .kSkkkkkk..
            .kSk.......
            .kSk.......
            .kSk.......
            .kSk.......
            .kSk.......
            .kSk.......
            ..k........""";
    static final String GLASS = """
            .kkkkkkkkkkkk.
            kGLLLLLLLLLLGk
            kGGGGGGGGGGGGk
            .kWkkkkkkkkWk.
            .kWkGGGGGGkWk.
            ..kWGGGGGGWk..
            ...kWGGGGWk...
            ....kWGGWk....
            .....kWWk.....
            .....kWWk.....
            ....kWkkWk....
            ...kWkkkkWk...
            ..kWkkkkkkWk..
            .kWkGGGGGGkWk.
            .kWGGGGGGGGWk.
            kGGGGGGGGGGGGk
            kggggggggggggk
            .kkkkkkkkkkkk.""";
    static final String SIGN = """
            .......kk.......
            ..kkkkkggkkk....
            .kLLLLLLLLLLkk..
            .kGGGGGGGGGGGGk.
            .kGGGGGGGGGGGGk.
            .kGGGGGGGGGGkk..
            ..kkkkkggkkk....
            .....kkggkkkkk..
            ...kkLLLLLLLLLk.
            ..kGGGGGGGGGGGk.
            ..kGGGGGGGGGGGk.
            ...kkGGGGGGGGGk.
            .....kkggkkkkk..
            ......kggk......
            ......kggk......
            .......kk.......""";
    static final String PIN = """
            ...kkkkkk...
            ..kGGGGGGk..
            .kGLLGGGGGk.
            kGLGGGGGGGGk
            kGGGnnnnGGGk
            kGGGnnnnGGGk
            kGGGnnnnGGGk
            kGGGGGGGGGGk
            .kGGGGGGGgk.
            ..kGGGGggk..
            ...kGGggk...
            ....kGgk....
            ....kGgk....
            .....kk.....
            ............""";
    static final String GEAR = """
            ......kkk......
            ..kk.kSSSk.kk..
            .kSSkkSSSkkSSk.
            .kSSSSSSSSSSSk.
            ..kSSSSSSSSSk..
            .kkSSkkkkkSSkk.
            kSSSSk...kSSSSk
            kSSSSk...kSSSSk
            kSSSSk...kSSSSk
            .kkSSkkkkkSSkk.
            ..kSSSSSSSSSk..
            .kSSSSSSSSSSSk.
            .kSSkkSSSkkSSk.
            ..kk.kSSSk.kk..
            ......kkk......""";
    static final String CHECK = """
            ..........kk.
            .........kAAk
            ........kAAAk
            .kk....kAAAk.
            kAAk..kAAAk..
            kAAAkkAAAk...
            .kAAAAAAk....
            ..kAAAAk.....
            ...kAAk......
            ....kk.......
            .............""";
    static final String TICK = """
            .........nn
            ........nnn
            .......nnn.
            nn....nnn..
            nnn..nnn...
            .nnnnnn....
            ..nnnn.....
            ...nn......""";
    static final String HERE = """
            ......k......
            .....kWk.....
            .....kWk.....
            ....kWRWk....
            ....kWRWk....
            ...kWRRRWk...
            ...kWRRRWk...
            ..kWRRRRRWk..
            ..kWRRRRRWk..
            .kWRRRWRRRWk.
            .kWRRWkWRRWk.
            kWRRWk.kWRRWk
            kWRWk...kWRWk
            kWWk.....kWWk
            .kk.......kk.""";
    static final String QUESTION = """
            ..tttttttttttt..
            .twwwwwwwwwwwwt.
            twwwwwnnnnwwwwwt
            twwwwnnwwnnwwwwt
            twwwwwwwwnnwwwwt
            twwwwwwwnnwwwwwt
            twwwwwwnnwwwwwwt
            twwwwwwwwwwwwwwt
            twwwwwwnnwwwwwwt
            twwwwwwnnwwwwwwt
            .twwwwwwwwwwwwt.
            ..tttwwttttttt..
            ....twt.........
            ....tt..........""";
    static final String PLAIN = """
            .........k..............
            ........kWkkkkkk........
            ........kSLLLLLGk.......
            ........kSGGGGGGk.......
            ........kSGGGGGGk.......
            ........kSGGGGGgk.......
            ........kSkkkkkk........
            ........kSk.............
            .....kkkkSkkkk..........
            ...kkWWSSSSSSSkkkk......
            ..kWWSSSSSSSSSSssskk....
            .kWSSSSSSSSSSSssssssk...
            kWSSSSssSSSSsssssssssk..
            kSSSSssssSSssssssddsssk.
            kSSSsssssssssssddddddsk.
            .kkkkkkkkkkkkkkkkkkkkk..""";
    static final String TOWN = """
            ...............k..........
            ..............kWk.........
            .............kWSSk........
            ............kWSSSSk.......
            ...k.......kWSSSSSSk......
            ..ksk.....kWSSSSSSSSk.....
            ...k..k..kWSSSSSSSSSSk....
            .....kWk..ksssssssddk.....
            ....kWSSk.ksGGssssddk.....
            ...kWSSSSkksGGssssdWk.....
            ..kWSSSSSSksssssssWSSk....
            .kWSSSSSSSSkkkkkkWSSSSk...
            ..ksssssddk....kWSSSSSSk..
            ..ksGGssddk...kWSSSSSSSSk.
            ..ksGGssddk....ksssssddk..
            ..kssmmsddk....ksGGssddk..
            ...kkkkkkk.....ksGGssddk..
            ...............ksssssddk..
            ................kkkkkkk...""";
    static final String CASTLE = """
            .........k.k.k.k..........
            ........kWkSkSkSk.........
            ........kSkSkSkSk.........
            ........kWSSSSSssk........
            ........kWSSSSSssk........
            ........kWSSGGSssk........
            ........kWSSGGSssk........
            ..k.k.k.kWSSSSSssk.k.k.k..
            .kWkSkSkkWSSSSSsskkWkSkSk.
            .kSkSkSkkWSSSSSsskkSkSkSk.
            .kWSSsskkWSSSSSsskkWSSssk.
            .kWSSsskkWSSSSSsskkWSSssk.
            .kWGGsSSSWSSSSSssSSWGGssk.
            .kWGGssssWSSSSSssssWGGssk.
            .kWSSssssWSSSSSssssWSSssk.
            .kWSSssssWSmmmmssssWSSssk.
            .kWSSssssWSmmmmssssWSSssk.
            .kWSSssssWSmGGmssssWSSssk.
            .kWSSssssWSmGGmssssWSSssk.
            .kWSSssssWSmGGmssssWSSssk.
            .kWSSssssWSmGGmssssWSSssk.
            ..kkkkkkkkkkkkkkkkkkkkkk..
            ..........................""";
    static final String CAVE = """
            ..........kkkkk...........
            ........kkWWSSSkk.........
            .......kWWSSSSSSSkkk......
            ......kWSSSSSSSSssSSkk....
            .....kWSSSSSkkkkkssSSSk...
            ....kWSSSSkknnnnnkkssSSk..
            ...kWSSSSkmnnnnnnnmksssSk.
            ...kWSSSkmnnnnnnnnnmksssk.
            ..kWSSSskmnnnnnnnnnmkssssk
            ..kSSSsskmnnnnnnnnnmksdssk
            .kWSSssskmnnnnnnnnnmkssdsk
            .kSSsdsskmnnnnnnnnnmkssssk
            kWSSssdskmnnnnnnnnnmksdssk
            kSSssssskmnndddnnnnmkssddk
            kSsdsssskmddddddddnmksssdk
            ksssssddkddddddddddddkdddk
            .kkkkkkkkkkkkkkkkkkkkkkkk.""";
    static final String TOWER = """
            ..k.k.k.k.k.k..
            .kWkSkSkSkSksk.
            .kWSSSSSSSsssk.
            .kWSSSSSSSsssk.
            .kkkkkkkkkkkkk.
            ..kWSSSSSSssk..
            ..kWSSGGSSssk..
            ..kWSSGGSSssk..
            ..kWSSSSSSssk..
            ..kWSSSSSSssk..
            ..kdddddddddk..
            ..kWSSSSSSssk..
            ..kWSSGGSSssk..
            ..kWSSGGSSssk..
            ..kWSSSSSSssk..
            ..kWSSSSSSssk..
            ..kdddddddddk..
            ..kWSSSSSSssk..
            ..kWSmmmmSssk..
            ..kWSmGGmSssk..
            .kWSSmGGmSsssk.
            .kWSSmGGmSsssk.
            ..kkkkkkkkkkk..""";
    static final String SHIP = """
            ...kkkkkkk..kkkkkkk...........
            ..kWWWWWWWkkWWWWWWWk..........
            ...kkkSkkk..kkkSkkk.kkkkkkk...
            .....kSk......kSk..kWWWWWWWk..
            .....kSk......kSk...kkkSkkk...
            .....kSkkkkkkkkSkkkkkkkSk.....
            .....kSkSSSSSSSSSSSSSSkSk.....
            .....kSksssssssssssssskSk.....
            .....kSkssGssGssGssGsskSk.....
            .kkkkkSksssssssssssssskSkkkkk.
            kWWWWWWWWWWWWWWWWWWWWWWWWWWWWk
            kSSSSSSSSSSSSSSSSSSSSSSSSSSSSk
            .kssssssssssssssssssssssssssk.
            .kssssGsssGsssGsssGsssGsssssk.
            ..kksssssssssssssssssssssskk..
            ...kssssssssssssssssssssssk...
            ....kkddddddddddddddddddkk....
            .....kddddddddddddddddddk.....
            ......kkkddddddddddddkkk......
            .........kkkkkkkkkkkk.........
            ..............................
            ..............................""";
    static final String SHRINE = """
            ..............................
            ..............kk..............
            ............kkWWkk............
            ..........kkSSSSSSkk..........
            ........kkSSSSSSSSSSkk........
            ......kkSSSSSSSSSSSSSSkk......
            .k.k.kSSSSSSSSSSSSSSSSSSk.k.k.
            kWkSkSWWWWWWWWWWWWWWWWWWWkSkSk
            kSkSkSSSSSSSSSSSSSSSSSSSSkSkSk
            kWSSsskWSmmWSmmmmWSmmWSkWSSssk
            kWSSsskWSmmWSmmmmWSmmWSkWSSssk
            kWSSsskWSmmWSmmmmWSmmWSkWSSssk
            kWSSsskWSmmWSmmmmWSmmWSkWSSssk
            kWSSsskWSmmWSmGGmWSmmWSkWSSssk
            kWSSsskWSmmWSmGGmWSmmWSkWSSssk
            kWSSsskWSmmWSmGGmWSmmWSkWSSssk
            kWSSsskWSmmWSmGGmWSmmWSkWSSssk
            kWSSsskWSmmWSmGGmWSmmWSkWSSssk
            kWSSsSSSSSSSSSSSSSSSSSSSSSSssk
            kWSSsssssssssssssssssssssSSssk
            .kkkkkkkkkkkkkkkkkkkkkkkkkkkk.
            ..............................""";
    static final String FALLS = """
            ..........................
            ..........kkkkkkk.........
            ...kkkkkkkuWuuuuukkkkkk...
            ..kSSSSSSSuWuuWuuSSSSSSk..
            ..kSSSSSSSuWuuWuSSSSSSSk..
            ..kSSSSSSSuWSuWuSSSSSSSk..
            ..kssssssmuWSuWuSmssssdk..
            ..kssssssmuWSuWuSmssssdk..
            ..kssssssmuWSuWuSmssssdk..
            ..kssSSssmuWSuWuSmssssdk..
            ..kssssssmuWSuWuSmsSSsdk..
            ..kssssssmuWSuWuSmssssdk..
            ..kssssssmuWSuWuSmssssdk..
            ..ksSSSssmuWSuWuumssssdk..
            ..kssssssmuWuuWuumssssdk..
            ..kssssssmuWuuuuumssssdk..
            ..kssdddsmuuuuuuumdddddk..
            ..ksssssWWWWWWWWWWWddddk..
            ..kdduWWWuuuuuuuWWWWuudk..
            ...kkuuuuuWWWWWWuuuuuuk...
            .....kkkkkkkkkkkkkkkkk....
            ..........................""";
    static final String FOREST = """
            ........k..................
            .......ksk.......k.........
            ......kssdk.....ksk........
            ......ksddk....kssdk.......
            ....kksssddk.k.ksddk..k....
            ...kskkssdk.ksksssddkksk...
            ..kssdkssddkssdkssdkkssdk..
            ..ksddkssddksddkssddksddk..
            .ksssddkdkksssddksdksssddk.
            ..kssdkkkk.kssdkkkkkkssdk..
            .ksssddkskksssddkskksssddk.
            kssssdkssdksssdkssdksssdddk
            .kkkdkksddkkkdkksddkkkdkkk.
            ...kdksssddkkdksssddkkdk...
            ....k.kssdk..k.kssdk..k....
            .....ksssddk..ksssddk......
            ....kssssdddkkssssdddk.....
            .....kkkdkkk..kkkdkkk......
            .......kdk......kdk........
            ........k........k.........""";
    static final String PEAK = """
            ........k........
            .......ksk.......
            ......kssmk......
            .....kdddmmk.....
            ....kddmmmmmk....
            ...kdddmmmmmmk...
            ..kddddmmmmmmmk..
            .kddmmmmmmmmmmmk.
            kdddmmmmmmmmmmmmk
            kddddmmmmmmmmmmmk
            .kkkkkkkkkkkkkkk.
            .................""";
    static final String HILL = """
            ......k......
            .....ksk.....
            ....kddmk....
            ...kdddmmk...
            ..kdmmmmmmk..
            .kddmmmmmmmk.
            kdddmmmmmmmmk
            .kkkkkkkkkkk.
            .............""";
    static final String TREE = """
            ....k....
            ...ksk...
            ..ksdmk..
            ..kdmmk..
            .ksddmmk.
            ..kddmk..
            .ksddmmk.
            ksdddmmmk
            .kkkmkkk.
            ...kmk...
            ....k....""";
    static final String WAVE = """
            ...kk....kk....
            ..kddk..kddk...
            .kdkkdkkdkkdk..
            kdk..kddk..kdk.
            .k....kk....k..""";
    /** How a place is drawn on the way back, by the number in the data. */
    /** The friend of the guide: awake on the signpost of the nudge, asleep when nothing can be missed. */
    static final String AWAKE = """
            ..kk........kk..
            .kSsk......ksSk.
            .kSSskkkkkksSSk.
            .kSSSsssssSSSSk.
            kSSWWSSSSSWWSSsk
            kSWWWWWSWWWWWSsk
            kSWWGGGWGGGWWSsk
            kSWGGwkWwkGGWSsk
            kSWGGkkqkkGGWSsk
            kSWWGGqqqGGWWSsk
            kSSWWWWqWWWWSSsk
            .kSSSWWWWWSSSsk.
            kdsSSSSSSSSSssdk
            kdsSdSSdSSdSssdk
            kddsSSdSSdSSsddk
            kddsSdSSdSSdsddk
            kdddsSSdSSdsdddk
            .kddssSSSSssddk.
            ..kkdkqkkqkdkk..
            ....kqqkkqqk....""";
    static final String ASLEEP = """
            ................
            ..kk........kk..
            .kSsk......ksSk.
            .kSSskkkkkksSSk.
            .kSSSsssssSSSSk.
            kSSWWSSSSSWWSSsk
            kSWWWWWSWWWWWSsk
            kSWWWWWWWWWWWSsk
            kSWkWWkWkWWkWSsk
            kSWWkkWqWkkWWSsk
            kSSWWWqqqWWWSSsk
            kdSSSWWqWWSSSsdk
            kddsSSSSSSSSsddk
            kddsSdSSdSSdsddk
            kdddsSSdSSdsdddk
            .kddssSSSSssddk.
            ..kkdkqkkqkdkk..
            ....kqqkkqqk....""";
    static final String DREAM = """
            WWWWW...
            ...W....
            ..W.....
            .W...WWW
            WWWWW.W.
            .....W..
            .....WWW""";
    static final String LANTERN = """
            ...kkkk...
            ..kgkkgk..
            ..kk..kk..
            .kkkkkkkk.
            kggggggggk
            .kLLLLLLk.
            .kLGGGGLk.
            .kLGwwGLk.
            .kLGwwGLk.
            .kGGLLGGk.
            .kqGGGGqk.
            kggggggggk
            .kkkkkkkk.""";
    static final String POST = """
            ...........kk...........
            .....kkkkkkggkkkkkk.....
            ....kLLLLLLLLLLLLLLk....
            ..kkGGGGGGGGGGGGGGGk....
            .kGGGGGGGGGGGGGGGGGk....
            .kGGGqqqGqqqqGqqGGGk....
            ..kkGGGGGGGGGGGGGGGk....
            ....kqqqqqqqqqqqqqqk....
            .....kkkkkkggkkkkkk.....
            ..........kggk..........
            .....kkkkkkggkkkkkk.....
            ....kLLLLLLLLLLLLLLk....
            ....kGGGGGGGGGGGGGGGkk..
            ....kGGGGGGGGGGGGGGGGGk.
            ....kGGGqqqqGqqGqqqGGGk.
            ....kGGGGGGGGGGGGGGGkk..
            ....kqqqqqqqqqqqqqqk....
            .....kkkkkkggkkkkkk.....
            ..........kggk..........
            ..........kgqk..........
            ..........kggk..........
            ..........kggk..........
            ..........kqgk..........
            ..........kggk..........
            ..........kggk..........
            ..........kgqk..........
            ..........kggk..........
            ..........kggk..........
            ...d......kggk..........
            ...d.d....kqgk......d...
            .d.dd..d..kggk..d..dd.d.
            ..ddd.dd.kkggkk.dd.ddd..
            .mdmdmdmdmmmmmmdmdmdmdm.""";
    static final String STAIRS = """
            .........www
            .........wSS
            .........wSS
            ......wwwwSS
            ......wSSSSS
            ......wSSSSs
            ...wwwwSSSSs
            ...wSSSSSSss
            ...wSSSSSSss
            wwwwSSSSSsss
            wSSSSSSSssss
            wSSSSSSsssss""";
    /** Something that lies hidden: a glint on the ground. As big as a chest, so that both stand in the same rows. */
    static final String GLINT = """
            .....kkk........
            .....kLk........
            .....kLk........
            ....kGLGk.......
            ...kkGLGkk......
            kkkGGLwLGGkkk...
            kLLLLwwwLLLLk...
            kkkGGLwLGGkkk...
            ...kkGLGkk...k..
            ....kGLGk...kLk.
            .....kLk...kLwLk
            .....kLk....kLk.
            .....kkk.....k..""";
    /** One that was found has a tick, one that is gone a cross: not only another colour. */
    static final String TAKEN = """
            .....ttt........
            .....tMt........
            .....tMt........
            ....tMMMt.......
            ...ttMMMtt......
            tttMMMMMMMttt...
            tMMMMMMMMMMMtkk.
            tttMMMMMMMttkAAk
            ...ttMMkkt.kAAk.
            ....tMMkAkkAAkt.
            .....tMkAAAAkMMt
            .....tMtkAAktMt.
            .....ttt.kk..t..""";
    static final String GONE = """
            .....SSS........
            .....SnS........
            .....SnS........
            ....SnnnS.......
            ...SSnnnSS......
            SSSnnnnnnnSSS...
            SnnnnnnnkknnSkk.
            SSSnnnnnkSkSkSk.
            ...SSnnnSkSkSk..
            ....SnnnS.kSknS.
            .....SnS.kSkSknS
            .....SnSkSk.kSk.
            .....SSSkk...kk.""";
    static final String PERSON = """
            ....kkkk....
            ...kWWWWk...
            ..kWWWWWSk..
            ..kWWWWWSk..
            ..kWWWWSSk..
            ...kWSSSk...
            ..kkkSSkkk..
            .kWWWWWWSSk.
            kWWWWWWWSSSk
            kWWWWWWWSSSk
            kWWWWWWWSSSk
            kkkkkkkkkkkk""";
    private static final String[] PLACES = { PLAIN, TOWN, CASTLE, CAVE, TOWER, FALLS, SHRINE, SHIP, FOREST };

    private static final Map<String, Bitmap> made = new HashMap<>();
    private static final Paint paint = new Paint();
    private static final RectF at = new RectF();

    static String place(int look) { return look > 0 && look < PLACES.length ? PLACES[look] : PLAIN; }
    static int width(String art) { return art.indexOf('\n'); }
    static int height(String art) { return (art.length() + 1) / (width(art) + 1); }

    /** With its top left corner at x, y; every square of it is k wide. */
    static void draw(Canvas c, String art, float k, float x, float y, float strength) {
        Bitmap b = made.get(art);
        if (b == null) made.put(art, b = make(art));
        paint.setFilterBitmap(false);
        paint.setAlpha(Math.round(255 * strength));
        at.set(x, y, x + k * b.getWidth(), y + k * b.getHeight());
        c.drawBitmap(b, null, at, paint);
    }
    private static Bitmap make(String art) {
        int w = width(art), h = height(art);
        int[] px = new int[w * h];
        for (int i = 0; i < px.length; i++) {
            int ink = INKS.indexOf(art.charAt(i / w * (w + 1) + i % w));
            px[i] = ink < 0 ? Color.TRANSPARENT : 0xff000000 | COLORS[ink];
        }
        return Bitmap.createBitmap(px, w, h, Bitmap.Config.ARGB_8888);
    }
}
