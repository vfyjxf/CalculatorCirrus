package dev.vfyjxf.cirrus.ui;

import dev.vfyjxf.cloudlib.api.ui.texture.BatchableTexture;
import dev.vfyjxf.cloudlib.api.ui.texture.SizedTexture;
import dev.vfyjxf.cloudlib.api.ui.texture.VisualTexture;
import net.minecraft.client.gui.GuiGraphics;

/**
 * Procedural sharp 90-degree Minecraft OreUI textures with crisp pixel bevels and ledges.
 */
public final class OreUiTextures {

    private OreUiTextures() {}

    public static VisualTexture raised(
        int face,
        int highlight,
        int ledge,
        int outerInk,
        int ledgeHeight,
        int borderWidth
    ) {
        return new RaisedTexture(face, highlight, ledge, outerInk, Math.max(0, ledgeHeight), Math.max(1, borderWidth));
    }

    public static VisualTexture pressed(int face, int topShadow, int bottomLip, int outerInk) {
        return new PressedTexture(face, topShadow, bottomLip, outerInk);
    }

    public static VisualTexture oreBrick(
        int face,
        int rim,
        int lipMid,
        int lipDeep,
        int border,
        int contourColor
    ) {
        return new OreBrickTexture(face, rim, lipMid, lipDeep, contourColor != 0 ? contourColor : border);
    }

    public static VisualTexture oreBrickPressed(int faceActive, int innerRim, int border, int contourColor) {
        return new OreBrickPressedTexture(faceActive, innerRim, contourColor != 0 ? contourColor : border);
    }

    public static VisualTexture searchField(int face, int topShadow, int bottomLip, int border) {
        return new SearchFieldTexture(face, topShadow, bottomLip, border);
    }

    public static VisualTexture slot(int cavity, int topShadow, int leftShadow, int calmRim) {
        return new SlotTexture(cavity, topShadow, leftShadow, calmRim);
    }

    public static VisualTexture flatBox(int fill, int border) {
        return new FlatBoxTexture(fill, border);
    }

    public static SizedTexture oreSwitch(
        boolean knobRight,
        boolean activeTrack,
        boolean hovered,
        int trackOff,
        int trackOn,
        int thumbFace,
        int thumbHighlight,
        int thumbLedge,
        int outerInk,
        int hoverInk
    ) {
        return new OreSwitchTexture(
            knobRight,
            activeTrack,
            hovered,
            trackOff,
            trackOn,
            thumbFace,
            thumbHighlight,
            thumbLedge,
            outerInk,
            hoverInk
        );
    }

    public static final class Dark {
        public static final int outerInk = 0xFF0E1117;
        public static final int hoverOutline = 0xFFE8EEF7;
        public static final int contourWhite = 0xFFF2F4F8;
        public static final int dockFace = 0xF7292F3B;
        public static final int dockHighlight = 0xFF3E4759;
        public static final int dockLedge = 0xFF1B1F29;
        public static final int cardFace = 0xFF343B4A;
        public static final int cardHighlight = 0xFF4E586D;
        public static final int cardLedge = 0xFF212631;
        public static final int cardHoverFace = 0xFF3F485A;
        public static final int cardHoverHighlight = 0xFF5D6982;
        public static final int cardHoverLedge = 0xFF282E3B;
        public static final int cardSelectedFace = 0xFF2B3E59;
        public static final int cardSelectedHighlight = 0xFF4A6B96;
        public static final int cardSelectedLedge = 0xFF1B293D;
        public static final int cardSelectedBorder = 0xFF63BCFC;
        public static final int cardFooter = 0xFF2B313E;
        public static final int cardDivider = 0xFF434C5E;
        public static final int inputFace = 0xFF222834;
        public static final int inputShadow = 0xFF141821;
        public static final int inputLip = 0xFF3A4252;
        public static final int slotCavity = 0xFF242A36;
        public static final int slotTopShadow = 0xFF151921;
        public static final int slotLeftShadow = 0xFF191E28;
        public static final int slotRim = 0xFF3D4556;
        public static final int slotDarkCavity = 0xFF34242D;
        public static final int buttonUpFace = 0xFF434C5E;
        public static final int buttonUpHighlight = 0xFF6F7D99;
        public static final int buttonUpLedge = 0xFF2B3240;
        public static final int buttonHoverFace = 0xFF4F5A70;
        public static final int buttonHoverHighlight = 0xFF8494B3;
        public static final int buttonHoverLedge = 0xFF333B4C;
        public static final int buttonDownFace = 0xFF29303E;
        public static final int selectedSoftText = 0xFF94D4FF;
        // OreWidget Dark semantic brick tokens (Bedrock Emerald / Crimson / Gold / Cobalt)
        public static final int ctaPrimaryFace = 0xFF3C8527;
        public static final int ctaPrimaryHighlight = 0xFF68BD4F;
        public static final int ctaPrimaryLedge = 0xFF245716;
        public static final int ctaPrimaryLedgeDeep = 0xFF183B0E;
        public static final int ctaPrimaryBorder = 0xFF12290C;
        public static final int ctaDangerFace = 0xFFB82E35;
        public static final int ctaDangerHighlight = 0xFFE86B70;
        public static final int ctaDangerLedge = 0xFF7F1D22;
        public static final int ctaDangerLedgeDeep = 0xFF5C1216;
        public static final int ctaDangerBorder = 0xFF2B0B0D;
        public static final int ctaWarningFace = 0xFFD49A24;
        public static final int ctaWarningHighlight = 0xFFFFE07D;
        public static final int ctaWarningLedge = 0xFF966812;
        public static final int ctaWarningLedgeDeep = 0xFF6B480A;
        public static final int ctaWarningBorder = 0xFF3D2707;
        public static final int ctaWarningText = 0xFF1E1406;
        public static final int ctaAccentFace = 0xFF2B6CB0;
        public static final int ctaAccentHighlight = 0xFF66A8F0;
        public static final int ctaAccentLedge = 0xFF1B497A;
        public static final int ctaAccentLedgeDeep = 0xFF123254;
        public static final int ctaAccentBorder = 0xFF0D213B;
        public static final int meterTrack = 0xFF212631;
        public static final int meterBorder = 0xFF465064;
        public static final int scrollTrack = 0xFF1F242E;
        public static final int scrollThumb = 0xFF535F75;
        public static final int scrollThumbHighlight = 0xFF6E7D99;
        public static final int scrollThumbLedge = 0xFF353D4D;

        public static final VisualTexture dock = raised(dockFace, dockHighlight, dockLedge, outerInk, 2, 1);
        public static final VisualTexture card = raised(cardFace, cardHighlight, cardLedge, outerInk, 2, 1);
        public static final VisualTexture cardHover = raised(
            cardHoverFace,
            cardHoverHighlight,
            cardHoverLedge,
            outerInk,
            2,
            1
        );
        public static final VisualTexture cardSelected = raised(
            cardSelectedFace,
            cardSelectedHighlight,
            cardSelectedLedge,
            cardSelectedBorder,
            2,
            2
        );
        public static final VisualTexture flat = flatBox(cardFace, cardDivider);
        public static final VisualTexture inset = flatBox(0xFF232833, cardDivider);
        public static final VisualTexture recessed = searchField(inputFace, inputShadow, inputLip, outerInk);
        public static final VisualTexture slotBase = slot(slotCavity, slotTopShadow, slotLeftShadow, slotRim);
        public static final VisualTexture slotDark = slot(slotDarkCavity, slotTopShadow, slotLeftShadow, 0xFF693B47);
        public static final VisualTexture btnUp = raised(
            buttonUpFace,
            buttonUpHighlight,
            buttonUpLedge,
            outerInk,
            2,
            1
        );
        public static final VisualTexture btnHover = raised(
            buttonHoverFace,
            buttonHoverHighlight,
            buttonHoverLedge,
            hoverOutline,
            2,
            1
        );
        public static final VisualTexture btnDown = oreBrickPressed(buttonDownFace, buttonUpLedge, outerInk, 0);
        public static final VisualTexture btnSelectedBrick = oreBrickPressed(buttonDownFace, buttonUpLedge, outerInk, contourWhite);
        /** S1: physically-pressed recessed sky-cobalt for secondary toggles & embedded selected controls. */
        public static final VisualTexture btnSelectedSoft = pressed(0xFF253954, 0xFF121E30, 0xFF3C5C87, 0xFF63BCFC);
        public static final VisualTexture btnSelectedSoftHover = pressed(
            0xFF2D4666,
            0xFF16263D,
            0xFF4A70A3,
            hoverOutline
        );
        /** T1: raised 3D solid cobalt for primary tabs, left mode rail, and selected dropdown rows (never concave). */
        public static final VisualTexture btnSelectedSolid = raised(
            0xFF2264BA,
            0xFF5BA0F5,
            0xFF12396E,
            outerInk,
            2,
            1
        );
        public static final VisualTexture btnSelectedSolidHover = raised(
            0xFF2A72CE,
            0xFF72B2FF,
            0xFF164585,
            hoverOutline,
            2,
            1
        );
        public static final VisualTexture railActive = btnSelectedSolid;
        public static final VisualTexture railActiveHover = btnSelectedSolidHover;
        public static final VisualTexture ctaPrimary = oreBrick(
            ctaPrimaryFace,
            ctaPrimaryHighlight,
            ctaPrimaryLedge,
            ctaPrimaryLedgeDeep,
            ctaPrimaryBorder,
            0
        );
        public static final VisualTexture ctaPrimaryHover = oreBrick(
            0xFF499E30,
            0xFF8AE070,
            0xFF2E6B1D,
            0xFF1F4A13,
            ctaPrimaryBorder,
            contourWhite
        );
        public static final VisualTexture ctaPrimaryDown = oreBrickPressed(
            ctaPrimaryLedge,
            ctaPrimaryLedgeDeep,
            ctaPrimaryBorder,
            0
        );
        public static final VisualTexture ctaPrimarySelected = oreBrickPressed(
            ctaPrimaryLedge,
            ctaPrimaryHighlight,
            ctaPrimaryBorder,
            contourWhite
        );
        public static final VisualTexture ctaDanger = oreBrick(
            ctaDangerFace,
            ctaDangerHighlight,
            ctaDangerLedge,
            ctaDangerLedgeDeep,
            ctaDangerBorder,
            0
        );
        public static final VisualTexture ctaDangerHover = oreBrick(
            0xFFCE3A42,
            0xFFFF9499,
            0xFF942429,
            0xFF6E181D,
            ctaDangerBorder,
            contourWhite
        );
        public static final VisualTexture ctaDangerDown = oreBrickPressed(
            ctaDangerLedge,
            ctaDangerLedgeDeep,
            ctaDangerBorder,
            0
        );
        public static final VisualTexture ctaDangerSelected = oreBrickPressed(
            ctaDangerLedge,
            ctaDangerHighlight,
            ctaDangerBorder,
            contourWhite
        );
        public static final VisualTexture ctaWarning = oreBrick(
            ctaWarningFace,
            ctaWarningHighlight,
            ctaWarningLedge,
            ctaWarningLedgeDeep,
            ctaWarningBorder,
            0
        );
        public static final VisualTexture ctaWarningHover = oreBrick(
            0xFFE6AC32,
            0xFFFFEDA8,
            0xFFAD7A18,
            0xFF7D550D,
            ctaWarningBorder,
            contourWhite
        );
        public static final VisualTexture ctaWarningDown = oreBrickPressed(
            ctaWarningLedge,
            ctaWarningLedgeDeep,
            ctaWarningBorder,
            0
        );
        public static final VisualTexture ctaWarningSelected = oreBrickPressed(
            ctaWarningLedge,
            ctaWarningHighlight,
            ctaWarningBorder,
            contourWhite
        );
        public static final VisualTexture ctaAccent = oreBrick(
            ctaAccentFace,
            ctaAccentHighlight,
            ctaAccentLedge,
            ctaAccentLedgeDeep,
            ctaAccentBorder,
            0
        );
        public static final VisualTexture ctaAccentHover = oreBrick(
            0xFF3780CC,
            0xFF8AC0FA,
            0xFF225A96,
            0xFF18406B,
            ctaAccentBorder,
            contourWhite
        );
        public static final VisualTexture ctaAccentDown = oreBrickPressed(
            ctaAccentLedge,
            ctaAccentLedgeDeep,
            ctaAccentBorder,
            0
        );
        public static final VisualTexture ctaAccentSelected = oreBrickPressed(
            ctaAccentLedge,
            ctaAccentHighlight,
            ctaAccentBorder,
            contourWhite
        );
        public static final SizedTexture switchOff = oreSwitch(
            false,
            false,
            false,
            0xFF2A303D,
            ctaPrimaryFace,
            buttonUpFace,
            buttonUpHighlight,
            buttonUpLedge,
            outerInk,
            hoverOutline
        );
        public static final SizedTexture switchOffHover = oreSwitch(
            false,
            false,
            true,
            0xFF333A4A,
            0xFF3B9645,
            buttonHoverFace,
            buttonHoverHighlight,
            buttonHoverLedge,
            outerInk,
            hoverOutline
        );
        public static final SizedTexture switchOn = oreSwitch(
            true,
            true,
            false,
            0xFF2A303D,
            ctaPrimaryFace,
            0xFFE2E8F0,
            0xFFFFFFFF,
            0xFF94A3B8,
            outerInk,
            hoverOutline
        );
        public static final SizedTexture switchOnHover = oreSwitch(
            true,
            true,
            true,
            0xFF333A4A,
            0xFF3B9645,
            0xFFF8FAFC,
            0xFFFFFFFF,
            0xFFAAB8CC,
            outerInk,
            hoverOutline
        );
        public static final VisualTexture scrollTrackTex = flatBox(scrollTrack, cardDivider);
        public static final VisualTexture scrollThumbTex = raised(
            scrollThumb,
            scrollThumbHighlight,
            scrollThumbLedge,
            outerInk,
            1,
            1
        );
        public static final VisualTexture minimapFrame = flatBox(0xE8242A35, cardDivider);
        public static final VisualTexture meterTrackTex = flatBox(meterTrack, meterBorder);

        private Dark() {}
    }

    public static final class Light {
        public static final int outerInk = 0xFF23272F;
        public static final int hoverOutline = 0xFF1A6ED8;
        public static final int contourWhite = 0xFFFFFFFF;
        public static final int dockFace = 0xFAD6DBE4;
        public static final int dockHighlight = 0xFFF2F5FA;
        public static final int dockLedge = 0xFFAAB2C0;
        public static final int cardFace = 0xFFE7EBF1;
        public static final int cardHighlight = 0xFFFFFFFF;
        public static final int cardLedge = 0xFFB8C0CE;
        public static final int cardHoverFace = 0xFFF2F6FC;
        public static final int cardHoverHighlight = 0xFFFFFFFF;
        public static final int cardHoverLedge = 0xFFA6B9D4;
        public static final int cardSelectedFace = 0xFFC7DFFB;
        public static final int cardSelectedHighlight = 0xFFEBF4FF;
        public static final int cardSelectedLedge = 0xFF8CB4E0;
        public static final int cardSelectedBorder = 0xFF1557A6;
        public static final int cardFooter = 0xFFD9DEE7;
        public static final int cardDivider = 0xFFB5BDCB;
        public static final int inputFace = 0xFFF7F9FC;
        public static final int inputShadow = 0xFFB5BDCB;
        public static final int inputLip = 0xFFFFFFFF;
        public static final int inputBorder = 0xFF23272F;
        public static final int slotCavity = 0xFF949BA8;
        public static final int slotTopShadow = 0xFF59606E;
        public static final int slotLeftShadow = 0xFF687080;
        public static final int slotRim = 0xFFE6EAF0;
        public static final int slotDarkCavity = 0xFFB8949B;
        public static final int buttonUpFace = 0xFFE8ECF2;
        public static final int buttonUpHighlight = 0xFFFFFFFF;
        public static final int buttonUpLedge = 0xFFA6AEBC;
        /** LH-2: vivid cobalt invert hover for unmistakable contrast against bright stone cards & docks. */
        public static final int buttonHoverFace = 0xFF256CC7;
        public static final int buttonHoverHighlight = 0xFF62A4F5;
        public static final int buttonHoverLedge = 0xFF154485;
        public static final int buttonHoverBorder = 0xFF0E2B54;
        public static final int buttonDownFace = 0xFFC4CCD8;
        public static final int buttonDownShadow = 0xFF868F9F;
        public static final int buttonDownLip = 0xFFEFF2F7;
        public static final int selectedSoftText = 0xFF0C3263;
        // OreWidget Light semantic brick tokens
        public static final int ctaPrimaryFace = 0xFF408C2A;
        public static final int ctaPrimaryHighlight = 0xFF76D660;
        public static final int ctaPrimaryLedge = 0xFF2E691E;
        public static final int ctaPrimaryLedgeDeep = 0xFF235216;
        public static final int ctaPrimaryBorder = 0xFF2D6120;
        public static final int ctaDangerFace = 0xFFC2383F;
        public static final int ctaDangerHighlight = 0xFFEE7B80;
        public static final int ctaDangerLedge = 0xFF94282E;
        public static final int ctaDangerLedgeDeep = 0xFF741E23;
        public static final int ctaDangerBorder = 0xFF7E2429;
        public static final int ctaWarningFace = 0xFFDBA32C;
        public static final int ctaWarningHighlight = 0xFFFFE38A;
        public static final int ctaWarningLedge = 0xFFAE7A1B;
        public static final int ctaWarningLedgeDeep = 0xFF8C6012;
        public static final int ctaWarningBorder = 0xFF8A6014;
        public static final int ctaWarningText = 0xFF2B1D07;
        public static final int ctaAccentFace = 0xFF3173B8;
        public static final int ctaAccentHighlight = 0xFF73B1F2;
        public static final int ctaAccentLedge = 0xFF235891;
        public static final int ctaAccentLedgeDeep = 0xFF1B4673;
        public static final int ctaAccentBorder = 0xFF225387;
        public static final int meterTrack = 0xFFBCC4D1;
        public static final int meterBorder = 0xFF7D8696;
        public static final int scrollTrack = 0xFFC0C7D4;
        public static final int scrollThumb = 0xFFE4E8F0;
        public static final int scrollThumbHighlight = 0xFFFFFFFF;
        public static final int scrollThumbLedge = 0xFFA6AEBC;

        public static final VisualTexture dock = raised(dockFace, dockHighlight, dockLedge, outerInk, 2, 1);
        public static final VisualTexture card = raised(cardFace, cardHighlight, cardLedge, outerInk, 2, 1);
        public static final VisualTexture cardHover = raised(
            cardHoverFace,
            cardHoverHighlight,
            cardHoverLedge,
            hoverOutline,
            2,
            1
        );
        public static final VisualTexture cardSelected = raised(
            cardSelectedFace,
            cardSelectedHighlight,
            cardSelectedLedge,
            cardSelectedBorder,
            2,
            1
        );
        /** S1: physically-pressed recessed sky-cobalt for secondary toggles & embedded selected controls. */
        public static final VisualTexture btnSelectedSoft = pressed(0xFFC7DFFB, 0xFF79A8DE, 0xFFEDF5FF, 0xFF1557A6);
        public static final VisualTexture btnSelectedSoftHover = pressed(
            0xFFD6E9FD,
            0xFF8AB5E3,
            0xFFF5FAFF,
            hoverOutline
        );
        /** T1: raised 3D solid cobalt for primary tabs, left mode rail, and selected dropdown rows (never concave). */
        public static final VisualTexture btnSelectedSolid = raised(
            0xFF2268C4,
            0xFF63A8F7,
            0xFF123E7A,
            0xFF0F2A4F,
            2,
            1
        );
        public static final VisualTexture btnSelectedSolidHover = raised(
            0xFF2B76D6,
            0xFF7AB8FF,
            0xFF164A8F,
            0xFF0F2A4F,
            2,
            1
        );
        public static final VisualTexture railActive = btnSelectedSolid;
        public static final VisualTexture railActiveHover = btnSelectedSolidHover;
        public static final VisualTexture railHover = raised(
            buttonHoverFace,
            buttonHoverHighlight,
            buttonHoverLedge,
            buttonHoverBorder,
            2,
            1
        );
        public static final VisualTexture flat = flatBox(cardFace, cardDivider);
        public static final VisualTexture inset = flatBox(0xFFD9DEE7, cardDivider);
        public static final VisualTexture recessed = searchField(inputFace, inputShadow, inputLip, inputBorder);
        public static final VisualTexture slotBase = slot(slotCavity, slotTopShadow, slotLeftShadow, slotRim);
        public static final VisualTexture slotDark = slot(slotDarkCavity, 0xFF7D555E, 0xFF946A73, slotRim);
        public static final VisualTexture btnUp = raised(
            buttonUpFace,
            buttonUpHighlight,
            buttonUpLedge,
            outerInk,
            2,
            1
        );
        public static final VisualTexture btnHover = raised(
            buttonHoverFace,
            buttonHoverHighlight,
            buttonHoverLedge,
            buttonHoverBorder,
            2,
            1
        );
        public static final VisualTexture btnDown = oreBrickPressed(buttonDownFace, buttonDownShadow, outerInk, 0);
        public static final VisualTexture btnSelectedBrick = oreBrickPressed(buttonDownFace, buttonDownShadow, outerInk, hoverOutline);
        public static final VisualTexture ctaPrimary = oreBrick(
            ctaPrimaryFace,
            ctaPrimaryHighlight,
            ctaPrimaryLedge,
            ctaPrimaryLedgeDeep,
            ctaPrimaryBorder,
            0
        );
        public static final VisualTexture ctaPrimaryHover = oreBrick(
            0xFF4CA333,
            0xFF94EB80,
            0xFF367824,
            0xFF295E1B,
            ctaPrimaryBorder,
            contourWhite
        );
        public static final VisualTexture ctaPrimaryDown = oreBrickPressed(
            ctaPrimaryLedge,
            ctaPrimaryLedgeDeep,
            ctaPrimaryBorder,
            0
        );
        public static final VisualTexture ctaPrimarySelected = oreBrickPressed(
            ctaPrimaryLedge,
            ctaPrimaryHighlight,
            ctaPrimaryBorder,
            contourWhite
        );
        public static final VisualTexture ctaDanger = oreBrick(
            ctaDangerFace,
            ctaDangerHighlight,
            ctaDangerLedge,
            ctaDangerLedgeDeep,
            ctaDangerBorder,
            0
        );
        public static final VisualTexture ctaDangerHover = oreBrick(
            0xFFD4444C,
            0xFFFF9EA3,
            0xFFA63037,
            0xFF852429,
            ctaDangerBorder,
            contourWhite
        );
        public static final VisualTexture ctaDangerDown = oreBrickPressed(
            ctaDangerLedge,
            ctaDangerLedgeDeep,
            ctaDangerBorder,
            0
        );
        public static final VisualTexture ctaDangerSelected = oreBrickPressed(
            ctaDangerLedge,
            ctaDangerHighlight,
            ctaDangerBorder,
            contourWhite
        );
        public static final VisualTexture ctaWarning = oreBrick(
            ctaWarningFace,
            ctaWarningHighlight,
            ctaWarningLedge,
            ctaWarningLedgeDeep,
            ctaWarningBorder,
            0
        );
        public static final VisualTexture ctaWarningHover = oreBrick(
            0xFFE8B138,
            0xFFFFF0B3,
            0xFFBE8722,
            0xFF996A16,
            ctaWarningBorder,
            contourWhite
        );
        public static final VisualTexture ctaWarningDown = oreBrickPressed(
            ctaWarningLedge,
            ctaWarningLedgeDeep,
            ctaWarningBorder,
            0
        );
        public static final VisualTexture ctaWarningSelected = oreBrickPressed(
            ctaWarningLedge,
            ctaWarningHighlight,
            ctaWarningBorder,
            contourWhite
        );
        public static final VisualTexture ctaAccent = oreBrick(
            ctaAccentFace,
            ctaAccentHighlight,
            ctaAccentLedge,
            ctaAccentLedgeDeep,
            ctaAccentBorder,
            0
        );
        public static final VisualTexture ctaAccentHover = oreBrick(
            0xFF3E84CE,
            0xFF94C8FA,
            0xFF2A67A8,
            0xFF215387,
            ctaAccentBorder,
            contourWhite
        );
        public static final VisualTexture ctaAccentDown = oreBrickPressed(
            ctaAccentLedge,
            ctaAccentLedgeDeep,
            ctaAccentBorder,
            0
        );
        public static final VisualTexture ctaAccentSelected = oreBrickPressed(
            ctaAccentLedge,
            ctaAccentHighlight,
            ctaAccentBorder,
            contourWhite
        );
        public static final SizedTexture switchOff = oreSwitch(
            false,
            false,
            false,
            0xFF9AA3B2,
            ctaPrimaryFace,
            buttonUpFace,
            buttonUpHighlight,
            buttonUpLedge,
            outerInk,
            hoverOutline
        );
        public static final SizedTexture switchOffHover = oreSwitch(
            false,
            false,
            true,
            0xFFAAB3C2,
            0xFF38963D,
            0xFFEDF4FE,
            0xFFFFFFFF,
            0xFF96B6DE,
            outerInk,
            hoverOutline
        );
        public static final SizedTexture switchOn = oreSwitch(
            true,
            true,
            false,
            0xFF9AA3B2,
            ctaPrimaryFace,
            0xFFF2F5FA,
            0xFFFFFFFF,
            0xFFA6AEBC,
            outerInk,
            hoverOutline
        );
        public static final SizedTexture switchOnHover = oreSwitch(
            true,
            true,
            true,
            0xFFAAB3C2,
            0xFF38963D,
            0xFFEDF4FE,
            0xFFFFFFFF,
            0xFF96B6DE,
            outerInk,
            hoverOutline
        );
        public static final VisualTexture scrollTrackTex = flatBox(scrollTrack, meterBorder);
        public static final VisualTexture scrollThumbTex = raised(
            scrollThumb,
            scrollThumbHighlight,
            scrollThumbLedge,
            outerInk,
            1,
            1
        );
        public static final VisualTexture minimapFrame = flatBox(0xF0D6DBE4, outerInk);
        public static final VisualTexture meterTrackTex = flatBox(meterTrack, meterBorder);

        private Light() {}
    }

    private static int mul(int base, int tint) {
        return tint == 0xFFFFFFFF ? base : VisualTexture.multiply(base, tint);
    }

    private record RaisedTexture(int face, int highlight, int ledge, int outerInk, int ledgeHeight, int borderWidth)
            implements
                BatchableTexture {

        @Override
        public void render(GuiGraphics graphics, int x, int y, int width, int height) {
            if (width <= 0 || height <= 0) {
                return;
            }
            int bw = Math.min(borderWidth, Math.min(width, height) / 2);
            graphics.fill(x, y, x + width, y + height, outerInk);
            int ix = x + bw;
            int iy = y + bw;
            int iw = width - bw * 2;
            int ih = height - bw * 2;
            if (iw <= 0 || ih <= 0) {
                return;
            }
            int lh = ih >= ledgeHeight + 4 ? ledgeHeight : (ih >= 4 ? 1 : 0);
            int capH = ih - lh;
            if (lh > 0) {
                graphics.fill(ix, iy + capH, ix + iw, iy + ih, ledge);
            }
            graphics.fill(ix, iy, ix + iw, iy + capH, face);
            graphics.fill(ix, iy, ix + iw, iy + 1, highlight);
            graphics.fill(ix, iy, ix + 1, iy + capH, highlight);
            graphics.fill(ix + iw - 1, iy, ix + iw, iy + capH, highlight);
            if (lh > 0 && capH >= 3) {
                graphics.fill(ix, iy + capH - 1, ix + iw, iy + capH, highlight);
            }
        }

        @Override
        public void emit(VertexEmitter emitter, float x, float y, float width, float height, int color) {
            if (width <= 0f || height <= 0f) {
                return;
            }
            float bw = Math.min(borderWidth, Math.min(width, height) * 0.5f);
            emitter.colored(x, y, width, height, mul(outerInk, color));
            float ix = x + bw;
            float iy = y + bw;
            float iw = width - bw * 2f;
            float ih = height - bw * 2f;
            if (iw <= 0f || ih <= 0f) {
                return;
            }
            float lh = ih >= ledgeHeight + 4f ? ledgeHeight : (ih >= 4f ? 1f : 0f);
            float capH = ih - lh;
            if (lh > 0f) {
                emitter.colored(ix, iy + capH, iw, lh, mul(ledge, color));
            }
            emitter.colored(ix, iy, iw, capH, mul(face, color));
            int hi = mul(highlight, color);
            emitter.colored(ix, iy, iw, 1f, hi);
            emitter.colored(ix, iy, 1f, capH, hi);
            emitter.colored(ix + iw - 1f, iy, 1f, capH, hi);
            if (lh > 0f && capH >= 3f) {
                emitter.colored(ix, iy + capH - 1f, iw, 1f, hi);
            }
        }
    }

    private record PressedTexture(int face, int topShadow, int bottomLip, int outerInk) implements BatchableTexture {

        @Override
        public void render(GuiGraphics graphics, int x, int y, int width, int height) {
            if (width <= 0 || height <= 0) {
                return;
            }
            graphics.fill(x, y, x + width, y + height, outerInk);
            if (width <= 2 || height <= 2) {
                return;
            }
            graphics.fill(x + 1, y + 1, x + width - 1, y + height - 1, face);
            graphics.fill(x + 1, y + 1, x + width - 1, y + 2, topShadow);
            graphics.fill(x + 1, y + 1, x + 2, y + height - 1, topShadow);
            graphics.fill(x + 1, y + height - 2, x + width - 1, y + height - 1, bottomLip);
        }

        @Override
        public void emit(VertexEmitter emitter, float x, float y, float width, float height, int color) {
            if (width <= 0f || height <= 0f) {
                return;
            }
            emitter.colored(x, y, width, height, mul(outerInk, color));
            if (width <= 2f || height <= 2f) {
                return;
            }
            emitter.colored(x + 1f, y + 1f, width - 2f, height - 2f, mul(face, color));
            int sh = mul(topShadow, color);
            emitter.colored(x + 1f, y + 1f, width - 2f, 1f, sh);
            emitter.colored(x + 1f, y + 1f, 1f, height - 2f, sh);
            emitter.colored(x + 1f, y + height - 2f, width - 2f, 1f, mul(bottomLip, color));
        }
    }

    private record SearchFieldTexture(int face, int topShadow, int bottomLip, int border) implements BatchableTexture {

        @Override
        public void render(GuiGraphics graphics, int x, int y, int width, int height) {
            if (width <= 0 || height <= 0) {
                return;
            }
            graphics.fill(x, y, x + width, y + height, border);
            if (width <= 2 || height <= 2) {
                return;
            }
            graphics.fill(x + 1, y + 1, x + width - 1, y + height - 1, face);
            graphics.fill(x + 1, y + 1, x + width - 1, y + 2, topShadow);
            graphics.fill(x + 1, y + 1, x + 2, y + height - 1, topShadow);
            graphics.fill(x + 1, y + height - 2, x + width - 1, y + height - 1, bottomLip);
        }

        @Override
        public void emit(VertexEmitter emitter, float x, float y, float width, float height, int color) {
            if (width <= 0f || height <= 0f) {
                return;
            }
            emitter.colored(x, y, width, height, mul(border, color));
            if (width <= 2f || height <= 2f) {
                return;
            }
            emitter.colored(x + 1f, y + 1f, width - 2f, height - 2f, mul(face, color));
            int sh = mul(topShadow, color);
            emitter.colored(x + 1f, y + 1f, width - 2f, 1f, sh);
            emitter.colored(x + 1f, y + 1f, 1f, height - 2f, sh);
            emitter.colored(x + 1f, y + height - 2f, width - 2f, 1f, mul(bottomLip, color));
        }
    }

    private record SlotTexture(int cavity, int topShadow, int leftShadow, int calmRim) implements BatchableTexture {

        @Override
        public void render(GuiGraphics graphics, int x, int y, int width, int height) {
            if (width <= 0 || height <= 0) {
                return;
            }
            graphics.fill(x, y, x + width, y + height, cavity);
            if (width <= 2 || height <= 2) {
                return;
            }
            graphics.fill(x, y, x + width - 1, y + 1, topShadow);
            graphics.fill(x, y, x + 1, y + height - 1, leftShadow);
            if (height >= 20) {
                graphics.fill(x + 1, y + 1, x + width - 1, y + 2, leftShadow);
            }
            graphics.fill(x, y + height - 1, x + width, y + height, calmRim);
            graphics.fill(x + width - 1, y, x + width, y + height, calmRim);
        }

        @Override
        public void emit(VertexEmitter emitter, float x, float y, float width, float height, int color) {
            if (width <= 0f || height <= 0f) {
                return;
            }
            emitter.colored(x, y, width, height, mul(cavity, color));
            if (width <= 2f || height <= 2f) {
                return;
            }
            emitter.colored(x, y, width - 1f, 1f, mul(topShadow, color));
            emitter.colored(x, y, 1f, height - 1f, mul(leftShadow, color));
            if (height >= 20f) {
                emitter.colored(x + 1f, y + 1f, width - 2f, 1f, mul(leftShadow, color));
            }
            int rim = mul(calmRim, color);
            emitter.colored(x, y + height - 1f, width, 1f, rim);
            emitter.colored(x + width - 1f, y, 1f, height, rim);
        }
    }

    private record FlatBoxTexture(int fill, int border) implements BatchableTexture {

        @Override
        public void render(GuiGraphics graphics, int x, int y, int width, int height) {
            if (width <= 0 || height <= 0) {
                return;
            }
            graphics.fill(x, y, x + width, y + height, border);
            if (width > 2 && height > 2) {
                graphics.fill(x + 1, y + 1, x + width - 1, y + height - 1, fill);
            }
        }

        @Override
        public void emit(VertexEmitter emitter, float x, float y, float width, float height, int color) {
            if (width <= 0f || height <= 0f) {
                return;
            }
            emitter.colored(x, y, width, height, mul(border, color));
            if (width > 2f && height > 2f) {
                emitter.colored(x + 1f, y + 1f, width - 2f, height - 2f, mul(fill, color));
            }
        }
    }

    private record OreSwitchTexture(
        boolean knobRight,
        boolean activeTrack,
        boolean hovered,
        int trackOff,
        int trackOn,
        int thumbFace,
        int thumbHighlight,
        int thumbLedge,
        int outerInk,
        int hoverInk
    ) implements SizedTexture, BatchableTexture {

        @Override
        public int width() {
            return 20;
        }

        @Override
        public int height() {
            return 12;
        }

        @Override
        public void render(GuiGraphics graphics, int x, int y, int width, int height) {
            if (width <= 0 || height <= 0) {
                return;
            }
            int frameInk = hovered ? hoverInk : outerInk;
            int trackY = y + 1;
            int trackH = Math.max(6, height - 2);
            graphics.fill(x, trackY, x + width, trackY + trackH, frameInk);
            int trackFill = activeTrack ? trackOn : trackOff;
            graphics.fill(x + 1, trackY + 1, x + width - 1, trackY + trackH - 1, trackFill);
            if (width > 2 && trackH > 3) {
                graphics.fill(x + 1, trackY + 1, x + width - 1, trackY + 2, 0x3A000000);
            }
            int thumbW = Math.max(8, width / 2);
            int thumbX = knobRight ? x + width - thumbW : x;
            int thumbH = Math.max(8, height);
            int exposedW = width - thumbW - 1;
            if (exposedW >= 5 && trackH >= 6) {
                int gx = knobRight ? x + 1 + exposedW / 2 : x + thumbW + exposedW / 2;
                int gy = trackY + trackH / 2;
                if (activeTrack) {
                    graphics.fill(gx, gy - 2, gx + 1, gy + 2, 0xFFFFFFFF);
                } else {
                    int ringInk = 0xB8FFFFFF;
                    graphics.fill(gx - 1, gy - 2, gx + 2, gy - 1, ringInk);
                    graphics.fill(gx - 1, gy + 1, gx + 2, gy + 2, ringInk);
                    graphics.fill(gx - 1, gy - 1, gx, gy + 1, ringInk);
                    graphics.fill(gx + 1, gy - 1, gx + 2, gy + 1, ringInk);
                }
            }
            graphics.fill(thumbX, y, thumbX + thumbW, y + thumbH, frameInk);
            if (thumbW > 2 && thumbH > 4) {
                int ledgeH = thumbH >= 10 ? 2 : 1;
                int capH = thumbH - 2 - ledgeH;
                graphics.fill(thumbX + 1, y + 1 + capH, thumbX + thumbW - 1, y + thumbH - 1, thumbLedge);
                graphics.fill(thumbX + 1, y + 1, thumbX + thumbW - 1, y + 1 + capH, thumbFace);
                graphics.fill(thumbX + 1, y + 1, thumbX + thumbW - 1, y + 2, thumbHighlight);
                if (thumbW >= 9 && capH >= 6) {
                    int cx = thumbX + thumbW / 2;
                    int gripTop = y + 3;
                    int gripBot = y + 1 + capH - 1;
                    graphics.fill(cx - 2, gripTop, cx - 1, gripBot, thumbLedge);
                    graphics.fill(cx + 1, gripTop, cx + 2, gripBot, thumbLedge);
                }
            }
        }

        @Override
        public void emit(VertexEmitter emitter, float x, float y, float width, float height, int color) {
            if (width <= 0f || height <= 0f) {
                return;
            }
            int ink = mul(hovered ? hoverInk : outerInk, color);
            float trackY = y + 1f;
            float trackH = Math.max(6f, height - 2f);
            emitter.colored(x, trackY, width, trackH, ink);
            emitter.colored(x + 1f, trackY + 1f, width - 2f, trackH - 2f, mul(activeTrack ? trackOn : trackOff, color));
            if (width > 2f && trackH > 3f) {
                emitter.colored(x + 1f, trackY + 1f, width - 2f, 1f, mul(0x3A000000, color));
            }
            float thumbW = Math.max(8f, Math.round(width * 0.5f));
            float thumbX = knobRight ? x + width - thumbW : x;
            float thumbH = Math.max(8f, height);
            float exposedW = width - thumbW - 1f;
            if (exposedW >= 5f && trackH >= 6f) {
                float gx = (float) Math.floor(knobRight ? x + 1f + exposedW * 0.5f : x + thumbW + exposedW * 0.5f);
                float gy = (float) Math.floor(trackY + trackH * 0.5f);
                if (activeTrack) {
                    emitter.colored(gx, gy - 2f, 1f, 4f, mul(0xFFFFFFFF, color));
                } else {
                    int ringInk = mul(0xB8FFFFFF, color);
                    emitter.colored(gx - 1f, gy - 2f, 3f, 1f, ringInk);
                    emitter.colored(gx - 1f, gy + 1f, 3f, 1f, ringInk);
                    emitter.colored(gx - 1f, gy - 1f, 1f, 2f, ringInk);
                    emitter.colored(gx + 1f, gy - 1f, 1f, 2f, ringInk);
                }
            }
            emitter.colored(thumbX, y, thumbW, thumbH, ink);
            if (thumbW > 2f && thumbH > 4f) {
                float ledgeH = thumbH >= 10f ? 2f : 1f;
                float capH = thumbH - 2f - ledgeH;
                int ledgeColor = mul(thumbLedge, color);
                emitter.colored(thumbX + 1f, y + 1f + capH, thumbW - 2f, ledgeH, ledgeColor);
                emitter.colored(thumbX + 1f, y + 1f, thumbW - 2f, capH, mul(thumbFace, color));
                emitter.colored(thumbX + 1f, y + 1f, thumbW - 2f, 1f, mul(thumbHighlight, color));
                if (thumbW >= 9f && capH >= 6f) {
                    float cx = (float) Math.floor(thumbX + thumbW * 0.5f);
                    float gripH = capH - 3f;
                    emitter.colored(cx - 2f, y + 3f, 1f, gripH, ledgeColor);
                    emitter.colored(cx + 1f, y + 3f, 1f, gripH, ledgeColor);
                }
            }
        }
    }

    /**
     * OreWidget-style 3D brick with 1px crisp border/contour, bright inner rim, and two-tone 3D bottom lip.
     */
    private record OreBrickTexture(int face, int rim, int lipMid, int lipDeep, int outerBorder)
            implements
                BatchableTexture {

        @Override
        public void render(GuiGraphics graphics, int x, int y, int width, int height) {
            if (width <= 0 || height <= 0) {
                return;
            }
            graphics.fill(x, y, x + width, y + height, outerBorder);
            int ix = x + 1;
            int iy = y + 1;
            int iw = width - 2;
            int ih = height - 2;
            if (iw <= 0 || ih <= 0) {
                return;
            }
            int lh = ih >= 6 ? 2 : (ih >= 4 ? 1 : 0);
            int capH = ih - lh;
            if (lh >= 2) {
                graphics.fill(ix, iy + capH, ix + iw, iy + capH + 1, lipMid);
                graphics.fill(ix, iy + capH + 1, ix + iw, iy + ih, lipDeep);
            } else if (lh == 1) {
                graphics.fill(ix, iy + capH, ix + iw, iy + ih, lipMid);
            }
            graphics.fill(ix, iy, ix + iw, iy + capH, face);
            graphics.fill(ix, iy, ix + iw, iy + 1, rim);
            graphics.fill(ix, iy, ix + 1, iy + capH, rim);
            graphics.fill(ix + iw - 1, iy, ix + iw, iy + capH, rim);
            if (lh > 0 && capH >= 3) {
                graphics.fill(ix, iy + capH - 1, ix + iw, iy + capH, rim);
            }
        }

        @Override
        public void emit(VertexEmitter emitter, float x, float y, float width, float height, int color) {
            if (width <= 0f || height <= 0f) {
                return;
            }
            emitter.colored(x, y, width, height, mul(outerBorder, color));
            float ix = x + 1f;
            float iy = y + 1f;
            float iw = width - 2f;
            float ih = height - 2f;
            if (iw <= 0f || ih <= 0f) {
                return;
            }
            float lh = ih >= 6f ? 2f : (ih >= 4f ? 1f : 0f);
            float capH = ih - lh;
            if (lh >= 2f) {
                emitter.colored(ix, iy + capH, iw, 1f, mul(lipMid, color));
                emitter.colored(ix, iy + capH + 1f, iw, lh - 1f, mul(lipDeep, color));
            } else if (lh > 0f) {
                emitter.colored(ix, iy + capH, iw, lh, mul(lipMid, color));
            }
            emitter.colored(ix, iy, iw, capH, mul(face, color));
            int hi = mul(rim, color);
            emitter.colored(ix, iy, iw, 1f, hi);
            emitter.colored(ix, iy, 1f, capH, hi);
            emitter.colored(ix + iw - 1f, iy, 1f, capH, hi);
            if (lh > 0f && capH >= 3f) {
                emitter.colored(ix, iy + capH - 1f, iw, 1f, hi);
            }
        }
    }

    /**
     * OreWidget Fixed-Base Mechanical Press Physics: the bottom edge stays locked in place while the
     * upper cap depresses smoothly into the 2px bottom lip with darkened active face and inset rim.
     */
    private record OreBrickPressedTexture(int faceActive, int innerRim, int outerBorder) implements BatchableTexture {

        @Override
        public void render(GuiGraphics graphics, int x, int y, int width, int height) {
            if (width <= 0 || height <= 0) {
                return;
            }
            int travel = height >= 14 ? 2 : (height >= 8 ? 1 : 0);
            int cy = y + travel;
            int ch = height - travel;
            if (ch <= 0) {
                return;
            }
            graphics.fill(x, cy, x + width, cy + ch, outerBorder);
            int ix = x + 1;
            int iy = cy + 1;
            int iw = width - 2;
            int ih = ch - 2;
            if (iw <= 0 || ih <= 0) {
                return;
            }
            graphics.fill(ix, iy, ix + iw, iy + ih, faceActive);
            graphics.fill(ix, iy, ix + iw, iy + 1, innerRim);
            graphics.fill(ix, iy, ix + 1, iy + ih, innerRim);
            graphics.fill(ix + iw - 1, iy, ix + iw, iy + ih, innerRim);
            if (ih >= 3) {
                graphics.fill(ix, iy + ih - 1, ix + iw, iy + ih, innerRim);
            }
        }

        @Override
        public void emit(VertexEmitter emitter, float x, float y, float width, float height, int color) {
            if (width <= 0f || height <= 0f) {
                return;
            }
            float travel = height >= 14f ? 2f : (height >= 8f ? 1f : 0f);
            float cy = y + travel;
            float ch = height - travel;
            if (ch <= 0f) {
                return;
            }
            emitter.colored(x, cy, width, ch, mul(outerBorder, color));
            float ix = x + 1f;
            float iy = cy + 1f;
            float iw = width - 2f;
            float ih = ch - 2f;
            if (iw <= 0f || ih <= 0f) {
                return;
            }
            emitter.colored(ix, iy, iw, ih, mul(faceActive, color));
            int rimCol = mul(innerRim, color);
            emitter.colored(ix, iy, iw, 1f, rimCol);
            emitter.colored(ix, iy, 1f, ih, rimCol);
            emitter.colored(ix + iw - 1f, iy, 1f, ih, rimCol);
            if (ih >= 3f) {
                emitter.colored(ix, iy + ih - 1f, iw, 1f, rimCol);
            }
        }
    }
}
