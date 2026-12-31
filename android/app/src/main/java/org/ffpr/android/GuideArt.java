package org.ffpr.android;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;

import java.util.HashMap;
import java.util.Map;

/** The little drawings of the second screen, one letter for each square. All of them are our own. */
final class GuideArt {
    private static final String INKS = "nkmdAusSgWRGLqBbwtM";
    /** The one blue that is not the window's: that of water and of the enemies of the sea. */
    private static final int BLUE = INKS.indexOf('u');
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
    /** A castle of slender towers. */
    static final String ELVEN = """
            .............kGGk..........
            .............kGk...........
            .............k.............
            ............kWk............
            ...........kWSsk...........
            ..........kWSSddk..........
            .........kWSSSsddk.........
            .....k..kWSSSSssddk..k.....
            ....kWkkWSSSSSsssddkkWk....
            ...kWSsk.kWSSSSssk.kWSsk...
            ..kWSSddkkWSGGSsskkWSSddk..
            .kWSSSsddkWSGGSsskWSSSsddk.
            kWSSSSssddkSSSSskWSSSSssddk
            ..kWSSsskkWSSSSsskkWSSssk..
            ..kWSSsskkWSSSSsskkWSSssk..
            ..kWGGsskkWSSSSsskkWGGssk..
            ..kWGGsskkWSmmmsskkWGGssk..
            ..kWSSsskkWmmmmmskkWSSssk..
            ..kWSSsskkWmmGmmskkWSSssk..
            ..kWSSsskkWmGGGmskkWSSssk..
            ..kWSSsskkWmGGGmskkWSSssk..
            ..kWSSsskkWmGGGmskkWSSssk..
            ..kWSSsskkWmGGGmskkWSSssk..
            ...kkkkkkkkkkkkkkkkkkkkk...""";
    /** A castle that was given up. */
    static final String KEEP = """
            ...k.k....................
            ..kWkSk...................
            ..kWSSSkk.................
            ..kWSSsssk......k.........
            ..kWSSsssk.....kWk.k......
            ..kWmmSssk....kWSSkSk.....
            ..kWmmSssk....kWSSsssk....
            ..kWSSSssk.k..kWSSsssk....
            ..kWSSsssdkWkkkWmmsssk....
            ..kWSdSssWSSSSSWmmsssk....
            ..kWSSsssWSSdSSWSSsssk.k..
            ..kWSSsssWSSSSSWSSssskkSk.
            ..kWSSsdsWSmmmSWSdsssWSssk
            ..kWSSsssWmmmmmWSSsssWSssk
            ..kWdSsssWmmmmmWSSsssWdssk
            ..kWSSsssWmmmmmWSSsdsWSssk
            ..kWSSsssWmmmmmWSSsssWSssk
            .kSWSSsssWmmmmmWSSsssWSssk
            kWSsSSsssWmmmmmWSSsssWSssk
            .kkkkkkkkkkkkkkkkkkkkkkkk.""";
    static final String DEAD = """
            .k..k....
            .kk.k.k..
            ..kkk.k..
            ...kkkk..
            ...kk....
            ...kk....
            ..kkkk...""";
    static final String REED = """
            .b...b.
            .B.b.B.
            .B.B.s.
            .s.B.s.
            .s.s.s.
            sssssss""";
    static final String TROPHY = """
            ...nnnnnnnnn...
            .nnLGGGGGGGqnn.
            nGGLGGGGGGGqGGn
            nGnLGGGGGGGqnGn
            nGnLGGGGGGGqnGn
            .nGLGGGGGGGqGn.
            ..nGLGGGGGqGn..
            ...nLGGGGGqn...
            ....nLGGGqn....
            .....nLGqn.....
            .....nLGqn.....
            ....nLGGGqn....
            ...nbbbbbbbn...
            ...nBBBBBBbn...
            ....nnnnnnn....""";
    static final String LOCK = """
            ....nnnnnn....
            ...nSSSSSSn...
            ..nSSssssSSn..
            ..nSsnnnnsSn..
            ..nSsn..nsSn..
            .nnSsnnnnsSnn.
            nLGGGGGGGGGGGn
            nGGGGGGGGGGGqn
            nGGGGGnnGGGGqn
            nGGGGGnnGGGGqn
            nGGGGGGnGGGGqn
            nGGGGGGGGGGGqn
            nGqqqqqqqqqqqn
            .nnnnnnnnnnnn.""";
    static final String LEVEL = """
            ......nn......
            .....nLGn.....
            ....nLGGGn....
            ...nLGGGGGn...
            ..nLGGGGGGGn..
            .nLGGGGGGGGqn.
            nLGGGGGGGGGGqn
            .nnnLGGGGqnnn.
            ...nLGGGGqn...
            ....nnnnnn....
            ...nLGGGGqn...
            ....nnnnnn....
            ...nqqqqqqn...
            ....nnnnnn....""";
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
    private static final String SMALL_TICK = """
            ......kk.
            .....kAAk
            kk..kAAk.
            kAkkAAk..
            kAAAAk...
            .kAAk....
            ..kk.....""";
    private static final String SMALL_CROSS = """
            kk...kk
            kSk.kSk
            .kSkSk.
            ..kSk..
            .kSkSk.
            kSk.kSk
            kk...kk""";
    /** One that was found has a tick, one that is gone a cross: not only another colour. */
    static final String TAKEN = over(GLINT.replace('k', 't').replace('G', 'M').replace('L', 'M').replace('w', 'M'), SMALL_TICK, 7, 6),
            GONE = over(GLINT.replace('k', 'S').replace('G', 'n').replace('L', 'n').replace('w', 'n'), SMALL_CROSS, 8, 6);
    /** At the end of what opens something. */
    static final String ARROW = """
            SS....
            .SS...
            ..SS..
            ...SS.
            ....SS
            ...SS.
            ..SS..
            .SS...
            SS....""";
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
    /** A chest that was not opened in time: the closed one without its colours. */
    static final String MISSED = CHEST.replace('G', 'S').replace('q', 't').replace('L', 'w').replace('B', 'n').replace('b', 'n');
    // the signs on the map of the game, 12 squares each: they stand on a dark disc, so they need no edge of their own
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
    static final String DOOR = """
            ...qqqqqq...
            ..qLLLLLLq..
            .qLGGGGGGGq.
            .qLGqGGqGGq.
            .qLGqGGqGGq.
            .qLGqGGqGGq.
            .qLGGGGGGGq.
            .qLGGGGGnGq.
            .qLGqGGqGGq.
            .qLGqGGqGGq.
            .qLGqGGqGGq.
            .qGGGGGGGGq.""";
    static final String WORLD = """
            ....uuuu....
            ..uuAAuuuu..
            .uuAAAAuuuu.
            .uAAAAuuAAu.
            uuAAAAuAAAAu
            uuuAAuuAAAAu
            uuuuAuuuAAuu
            uuuAAAuuAuuu
            .uuAAAuuuuu.
            .uuuAAuuuAu.
            ..uuAuuuuu..
            ....uuuu....""";
    static final String BOTTLE = """
            ....wwww....
            ....wSSw....
            .....ww.....
            .....ww.....
            ....wwww....
            ...wuuuuw...
            ..wuuuuuuw..
            .wuWWuuuuuw.
            .wuWuuuuuuw.
            .wuuuuuuuuw.
            ..wuuuuuuw..
            ...wwwwww...""";
    static final String SWORD = """
            ..........ww
            .........wSw
            ........wSw.
            .......wSw..
            ......wSw...
            .G...wSw....
            .GG.wSw.....
            ..GGSw......
            ...GG.......
            ..qGGG......
            .qq..GG.....
            qq..........""";
    static final String SHIELD = """
            wwwwwwwwwwww
            wuuuuGGuuuuw
            wuuuuGGuuuuw
            wuuuuGGuuuuw
            wGGGGGGGGGGw
            wGGGGGGGGGGw
            wuuuuGGuuuuw
            .wuuuGGuuuw.
            .wuuuGGuuuw.
            ..wuuGGuuw..
            ...wuGGuw...
            ....wwww....""";
    static final String HEART = """
            .www....www.
            wwwwwwwwwwww
            wwSwwwwwwwww
            wSwwwwwwwwww
            wwwwwwwwwwww
            wwwwwwwwwwww
            .wwwwwwwwww.
            .wwwwwwwwww.
            ..wwwwwwww..
            ...wwwwww...
            ....wwww....
            .....ww.....""";
    static final String FLAME = """
            .....R......
            .....RR.....
            ....RRR.....
            ...RRRR.R...
            ..RRRRRRR...
            ..RRGGRRRR..
            .RRGGGGRRR..
            .RRGGLGGRRR.
            .RRGLLLGGRR.
            ..RRGLLLGR..
            ..RRRGGGRR..
            ....RRRR....""";
    /** The chest while it is opened: its lid lifts, and it is full of light. */
    static final String AJAR = """
            ..nnnnnnnnnnnn..
            .nLGGGGGGGGGGLn.
            nLGBBBBBBBBBBGqn
            nGBBBBBBBBBBBBqn
            nGbbbbbbbbbbbbqn
            nGGGGGnnnnGGGGqn
            nLwwwwwLLwwwwwLn
            nnnnnnnGqnnnnnnn
            nGGGGGnGqnGGGGqn
            nGBBBBnnnnBBBBqn
            nGBBBBBBBBBBBBqn
            nGbbbbbbbbbbbbqn
            nqqqqqqqqqqqqqGn
            nnnnnnnnnnnnnnnn""";
    static final String LIGHT = """
            ..nnnnnnnnnnnn..
            .nGBBBBBBBBBBGn.
            .nGbbbbbbbbbbqn.
            .nnnnnnnnnnnnnn.
            .nLLwwwwwwwwLLn.
            nLLwwwwwwwwwwLLn
            nGLLLLLLLLLLLLqn
            nnnnnnnnnnnnnnnn
            nGGGGGnGqnGGGGqn
            nGBBBBnnnnBBBBqn
            nGBBBBBBBBBBBBqn
            nGbbbbbbbbbbbbqn
            nqqqqqqqqqqqqqGn
            nnnnnnnnnnnnnnnn""";
    /** The owl between sleeping and waking: its eyes half open, its eyes shut, and when it breathes in. The first of its two letters while it falls asleep. */
    static final String DROWSY = """
            ..kk........kk..
            .kSsk......ksSk.
            .kSSskkkkkksSSk.
            .kSSSsssssSSSSk.
            kSSWWSSSSSWWSSsk
            kSWWWWWSWWWWWSsk
            kSWWSSSWSSSWWSsk
            kSWkkkkWkkkkWSsk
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
    static final String BLINK = """
            ..kk........kk..
            .kSsk......ksSk.
            .kSSskkkkkksSSk.
            .kSSSsssssSSSSk.
            kSSWWSSSSSWWSSsk
            kSWWWWWSWWWWWSsk
            kSWWWWWWWWWWWSsk
            kSWWWWWWWWWWWSsk
            kSWkkkWqWkkkWSsk
            kSWWWWqqqWWWWSsk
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
    static final String BREATH = """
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
            kddsSSSSSSSSsddk
            kddsSdSSdSSdsddk
            kdddsSSdSSdsdddk
            .kddssSSSSssddk.
            ..kkdkqkkqkdkk..
            ....kqqkkqqk....""";
    static final String NODDING = """
            WWWWW...
            ...W....
            ..W.....
            .W......
            WWWWW...
            ........
            ........""";
    /** The same flame a moment later, and one that has only just caught. */
    static final String FLICKER = """
            ............
            .......R....
            .....RRR....
            .R..RRRR....
            ..RRRRRRR...
            ..RRGGRRRR..
            .RRGGLGRRR..
            .RRGLLGGRRR.
            .RRGLLLGGRR.
            ..RRGLLLGR..
            ..RRRGGGRR..
            ....RRRR....""";
    static final String SPARK = """
            ............
            ............
            ............
            ............
            ............
            ............
            ............
            .RRGGGGRRR..
            .RRGGLGGRRR.
            .RRGLLLGGRR.
            ..RRGLLLGR..
            ..RRRGGGRR..""";
    static final String BED = """
            ............
            ww..........
            ww..........
            ww.www......
            wwwwwwuuuuu.
            wwwwwwuuuuuu
            wwSSSSuuuuuu
            wwwwwwwwwwww
            wwwwwwwwwwww
            ww........ww
            ww........ww
            ............""";
    static final String BELL = """
            .....GG.....
            ....GGGG....
            ...GLGGGG...
            ..GLGGGGqG..
            ..GLGGGGqG..
            ..GLGGGGqG..
            ..GLGGGGqG..
            .GGLGGGGqGG.
            GGGGGGGGGGGG
            GGGGGGGGGGGG
            .....qq.....
            .....qq.....""";
    static final String MUG = """
            .wwwwwww....
            wwwwwwwww...
            wwwwwwwww...
            GGwGGGwGG...
            GLGGGGGqGGG.
            GLGGGGGqG.GG
            GLGGGGGqG..G
            GLGGGGGqG..G
            GLGGGGGqG.GG
            GLGGGGGqGGG.
            GGGGGGGGG...
            .qqqqqqq....""";
    static final String RING = """
            ....uWWu....
            ...uWWuuu...
            ....uuuu....
            ....GuuG....
            ..GGGGGGGG..
            .GGG....GGG.
            .GG......GG.
            .GG......GG.
            .GG......GG.
            .GGG....GGG.
            ..GGGGGGGG..
            ....GGGG....""";
    static final String FEATHER = """
            ........GGG.
            ......GGLGG.
            .....GGLGGG.
            ....GGLGGG..
            ...GGLGGGG..
            ...GLGGGG...
            ..GGLGGG....
            ..GLGGG.....
            ..GLGG......
            .qGG........
            .q..........
            q...........""";
    static final String UNKNOWN = """
            ...wwwwww...
            ..wwwwwwww..
            .www....www.
            .ww.....www.
            .......www..
            ......www...
            .....www....
            .....ww.....
            .....ww.....
            ............
            .....ww.....
            .....ww.....""";
    /** By the number that the game gives to each (MinimapIconType). */
    private static final String[] SIGNS = { UNKNOWN, UNKNOWN, STAIRS, WORLD, DOOR, UNKNOWN, BOTTLE, SWORD, SHIELD, HEART, FLAME, BED, BELL, MUG, RING, FEATHER };
    /** How a place is drawn on the way back, by the number in the data. */
    private static final String[] PLACES = { PLAIN, TOWN, CASTLE, CAVE, TOWER, FALLS, SHRINE, SHIP, FOREST, ELVEN, KEEP };

    private static final String DISC = """
            .....GGGGGGG.....
            ...GGLLLLLGGGG...
            ..GLLGGGGGGGGGq..
            .GLGGGGGGGGGGGqq.
            .GLGGGGGGGGGGGqq.
            GLGGGGGGGGGGGGGqq
            GLGGGGGGGGGGGGGqq
            GLGGGGGGGGGGGGGqq
            GLGGGGGGGGGGGGGqq
            GLGGGGGGGGGGGGGqq
            GLGGGGGGGGGGGGGqq
            GLGGGGGGGGGGGGGqq
            .GGGGGGGGGGGGGqq.
            .GGGGGGGGGGGGGqq.
            ..GGGGGGGGGGGqq..
            ...qGGGGGGGqqq...
            .....qqqqqqq.....""";
    private static final String SMALL_DISC = """
            ....GGGGG....
            ..GGLLLLGGG..
            .GLLGGGGGGGq.
            .GLGGGGGGGGq.
            GLGGGGGGGGGqq
            GLGGGGGGGGGqq
            GLGGGGGGGGGqq
            GLGGGGGGGGGqq
            GGGGGGGGGGGqq
            .GGGGGGGGGqq.
            .GGGGGGGGGqq.
            ..qGGGGGqqq..
            ....qqqqq....""";
    private static final String BLANK = swap(DISC, "GLq", "dsM"), SMALL_BLANK = swap(SMALL_DISC, "GLq", "dsM");
    /** What stands on a medal. */
    private static final String[][] MEDALS = {
            { "coin", "..XXXX./.X....X/X....../X....../X..XXXX/X.....X/.X....X/..XXXX." },
            { "chest", ".XXXXXXX./X.......X/XXXX.XXXX/X..X.X..X/X..XXX..X/X.......X/XXXXXXXXX" },
            { "foe", "X.....X/XX...XX/XXXXXXX/X..X..X/XXXXXXX/XXXXXXX/X.X.X.X" },
            { "book", "XXXXXXX/X.....X/X.XXX.X/X.....X/X.XXX.X/X.....X/XXXXXXX/XXXXXXX" },
            { "place", "..XXX../.XXXXX./XX...XX/XX...XX/.XXXXX./..XXX../...X.../...X..." },
            { "puzzle", "..XX.../..XX.../XXXXX../XXXXXXX/XXXXXXX/XXXXX../X..XX../X..XX.." },
            { "level", "...X.../..XXX../.XXXXX./XXXXXXX/..XXX../..XXX../......./..XXX.." },
            { "job", "..XXX../..XXX../...X.../.XXXXX./X.XXX.X/..XXX../..X.X../..X.X.." },
            { "star", "....X..../....X..../...XXX.../XXXXXXXXX/.XXXXXXX./..XXXXX../..XX.XX../.XX...XX." },
            { "sword", "......XX/.....XXX/....XXX./X..XXX../XXXXX.../.XXX..../.XXXX.../XX..XX.." },
            { "spell", "...X.../...X.../..XXX../XXXXXXX/..XXX../...X.../...X..." },
            { "words", "XXXXXXXXX/X.......X/X.XXXXX.X/X.......X/X.XXX...X/XXXXXXXXX/..XX...../..X......" },
            { "note", "..XXXXXX/..XXXXXX/..X....X/..X....X/..X....X/.XX...XX/XXX..XXX/XX...XX." } };
    private static final String[] DIGITS = { "XXX/X.X/X.X/X.X/X.X/X.X/XXX", ".X./XX./.X./.X./.X./.X./XXX", "XXX/..X/..X/XXX/X../X../XXX", "XXX/..X/..X/XXX/..X/..X/XXX",
            "X.X/X.X/X.X/XXX/..X/..X/..X", "XXX/X../X../XXX/..X/..X/XXX", "XXX/X../X../XXX/X.X/X.X/XXX", "XXX/..X/..X/.XX/.X./.X./.X.", "XXX/X.X/X.X/XXX/X.X/X.X/XXX", "XXX/X.X/X.X/XXX/..X/..X/XXX" };
    private static final String NOBODY_KNOWS = "XXX/..X/..X/.XX/.X./.../.X.";
    private static final Map<String, Bitmap> made = new HashMap<>();
    private static final Map<String, String> pairs = new HashMap<>();
    private static final Paint paint = new Paint();
    private static final RectF at = new RectF();

    static String sign(int type) { return type > 0 && type < SIGNS.length ? SIGNS[type] : UNKNOWN; }
    static String place(int look) { return look > 0 && look < PLACES.length ? PLACES[look] : PLAIN; }
    static int width(String art) { return art.indexOf('\n'); }
    static int height(String art) { return (art.length() + 1) / (width(art) + 1); }

    /** Two things in one drawing, the second one in front, lower and to the right. */
    static String pair(String a, String b) {
        return pairs.computeIfAbsent(a + '|' + b, k -> over(a, b, 11, 8));
    }
    private static String over(String a, String b, int right, int down) {
        int w = Math.max(width(a), right + width(b)), h = Math.max(height(a), down + height(b));
        StringBuilder to = new StringBuilder();
        for (int y = 0; y < h; y++) {
            if (y > 0) to.append('\n');
            for (int x = 0; x < w; x++) {
                char front = ink(b, x - right, y - down);
                to.append(front != '.' ? front : ink(a, x, y));
            }
        }
        return to.toString();
    }
    static char ink(String art, int x, int y) { return x < 0 || y < 0 || x >= width(art) || y >= height(art) ? '.' : art.charAt(y * (width(art) + 1) + x); }

    /** A medal with a sign, or with the number of a part of the story ("7"), or "?" for what must not be told; not earned: without its gold. */
    static String medal(String sign, boolean earned) { return medal(sign, earned, false); }
    /** small: one of many side by side. */
    static String medal(String sign, boolean earned, boolean small) {
        return pairs.computeIfAbsent((small ? "s" : "") + (earned ? "M" : "H") + sign, k -> {
            String on = null;
            if (sign.equals("?")) on = NOBODY_KNOWS.replace('/', '\n');
            for (String[] s : MEDALS) if (s[0].equals(sign)) on = s[1].replace('/', '\n');
            if (on == null) for (char c : sign.toCharArray()) { String d = DIGITS[c - '0'].replace('/', '\n'); on = on == null ? d : beside(on, d); }
            return outline(stamp(earned ? small ? SMALL_DISC : DISC : small ? SMALL_BLANK : BLANK, on, earned ? 'b' : 'S'));
        });
    }
    /** What stands on the medal of a goal, by the name that the games give it. */
    static String stands(String name) {
        switch (name) {
            case "total_gil": return "coin";
            case "monster_hunt": return "foe";
            case "treasure_box": case "get_hidden_item": return "chest";
            case "picture_book": return "book";
            case "area_visit": return "place";
            case "level_all": return "level";
            case "job_master": return "job";
            case "pazzle_play": return "puzzle";
            case "word_master": return "words";
            case "magic_skill_master": case "all_summon": case "all_hidden_summon": case "magic_learning": case "blue_magic_master": case "magicite_collect": return "spell";
            case "piano_master": return "note";
            case "all_achievement": return "star";
            default: return "sword";
        }
    }
    /** A medal seen while it turns: part of its width is left, 1 is all of it. */
    static String turned(String medal, float part, boolean earned) {
        if (part >= 1) return medal;
        return pairs.computeIfAbsent(part + (earned ? "+" : "-") + medal, k -> {
            int w = width(medal), h = height(medal), n = Math.round(w * part);
            n -= 1 - n % 2;
            StringBuilder s = new StringBuilder();
            for (int y = 0; y < h; y++) {
                if (y > 0) s.append('\n');
                if (n <= 3) s.append(y == 0 || y == h - 1 ? ".nnn." : earned ? "nLGqn" : "nsdMn");
                else for (int i = 0; i < n; i++) s.append(ink(medal, (int) Math.rint(i * (w - 1) / (n - 1.0)), y));
            }
            return s.toString();
        });
    }
    static String swap(String art, String from, String to) {
        StringBuilder s = new StringBuilder(art);
        for (int i = 0; i < s.length(); i++) { int k = from.indexOf(s.charAt(i)); if (k >= 0) s.setCharAt(i, to.charAt(k)); }
        return s.toString();
    }
    static String beside(String a, String b) {
        String[] l = a.split("\n"), r = b.split("\n");
        StringBuilder s = new StringBuilder();
        for (int i = 0; i < l.length; i++) s.append(i > 0 ? "\n" : "").append(l[i]).append('.').append(r[i]);
        return s.toString();
    }
    private static String stamp(String under, String sign, char ink) {
        StringBuilder s = new StringBuilder(under);
        int x0 = (width(under) - width(sign)) / 2, y0 = (height(under) - height(sign)) / 2;
        for (int y = 0; y < height(sign); y++) for (int x = 0; x < width(sign); x++) if (ink(sign, x, y) != '.') s.setCharAt((y0 + y) * (width(under) + 1) + x0 + x, ink);
        return s.toString();
    }
    static String outline(String art) {
        StringBuilder s = new StringBuilder();
        for (int y = -1; y <= height(art); y++) {
            if (y >= 0) s.append('\n');
            for (int x = -1; x <= width(art); x++) {
                char c = ink(art, x, y);
                s.append(c != '.' ? c : ink(art, x - 1, y) != '.' || ink(art, x + 1, y) != '.' || ink(art, x, y - 1) != '.' || ink(art, x, y + 1) != '.' ? 'n' : '.');
            }
        }
        return s.toString();
    }
    /** 0: nothing is drawn. */
    static int color(char ink) { int i = INKS.indexOf(ink); return i < 0 ? 0 : COLORS[i]; }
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
            px[i] = ink < 0 ? Color.TRANSPARENT : 0xff000000 | (ink == BLUE ? COLORS[ink] : COLORS[ink]);
        }
        return Bitmap.createBitmap(px, w, h, Bitmap.Config.ARGB_8888);
    }
}
