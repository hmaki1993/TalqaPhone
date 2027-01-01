using System;
using System.IO;
using System.Net;
using System.Runtime.InteropServices;
using System.Text.RegularExpressions;
using System.Threading.Tasks;
using System.Windows;
using System.Windows.Controls;
using System.Windows.Forms.Integration;
using System.Windows.Input;
using System.Windows.Interop;
using System.Windows.Media;
using System.Windows.Media.Animation;
using System.Windows.Media.Effects;
using System.Windows.Media.Imaging;
using System.Windows.Shapes;
using System.Windows.Threading;

public class FalconDesktopNotchWindow : Window
{
    private const int GWL_EXSTYLE = -20;
    private const int WS_EX_TOOLWINDOW = 0x00000080;
    private const int WS_EX_NOACTIVATE = 0x08000000;

    [DllImport("user32.dll", EntryPoint = "GetWindowLongPtr")]
    private static extern IntPtr GetWindowLongPtr64(IntPtr hwnd, int index);

    [DllImport("user32.dll", EntryPoint = "SetWindowLongPtr")]
    private static extern IntPtr SetWindowLongPtr64(IntPtr hwnd, int index, IntPtr newStyle);

    [DllImport("user32.dll", EntryPoint = "GetWindowLong")]
    private static extern int GetWindowLong32(IntPtr hwnd, int index);

    [DllImport("user32.dll", EntryPoint = "SetWindowLong")]
    private static extern int SetWindowLong32(IntPtr hwnd, int index, int newStyle);

    private static long GetWindowExStyle(IntPtr hwnd)
    {
        return IntPtr.Size == 8 ? GetWindowLongPtr64(hwnd, GWL_EXSTYLE).ToInt64() : GetWindowLong32(hwnd, GWL_EXSTYLE);
    }

    private static void SetWindowExStyle(IntPtr hwnd, long style)
    {
        if (IntPtr.Size == 8) SetWindowLongPtr64(hwnd, GWL_EXSTYLE, new IntPtr(style));
        else SetWindowLong32(hwnd, GWL_EXSTYLE, unchecked((int)style));
    }

    public bool AllowRealClose = false;

    [DllImport("user32.dll")]
    private static extern bool SetForegroundWindow(IntPtr hWnd);

    public string NotifKey { get; private set; }

    private readonly string baseUrl;
    private readonly Action<string> onOpenInApp;
    private readonly Action<string> onDismissPhone;
    private readonly Action<string, string, Action<bool>> onSendReply;

    // Visual tree refs
    private Border shellBorder;
    private Border topDomeLayer;
    private Border bottomBounceLayer;
    private TranslateTransform shellTranslate;
    private ScaleTransform shellScale;

    // Compact pill view
    private Grid compactPanel;
    private Image compactIconImg;
    private TextBlock compactTitleTxt;
    private TextBlock compactPreviewTxt;
    private Ellipse compactDot;

    // Expanded card view
    private StackPanel expandedPanel;
    private Image expIconImg;
    private TextBlock expAppTxt;
    private TextBlock expTimeTxt;
    private TextBlock expTitleTxt;
    private TextBlock expMsgTxt;
    private ScrollViewer expMsgScroll;
    private Border otpChip;
    private TextBlock otpChipTxt;
    private Border replyContainer;
    private TextBox replyInput;
    private Border sendBtnBorder;
    private TextBlock sendBtnIcon;

    // State
    private DispatcherTimer autoCloseTimer;
    private bool isExpanded = false;
    private bool isMsgFullExpanded = false;
    private bool isHovering = false;
    private bool isTyping = false;
    private bool ignoreDeactivateUntilReady = false;
    private string currentOtp = null;
    private string currentFullText = "";
    private Color currentAccent = Color.FromRgb(228, 228, 231);

    // Swipe-right gesture state
    private bool isDragging = false;
    private bool didSwipe = false;
    private Point dragStartScreen;

    private const double WindowCanvasWidth = 448;
    private const double CompactW = 248;
    private const double ExpandedW = 396;

    public FalconDesktopNotchWindow(
        string baseUrl,
        Action<string> onOpenInApp,
        Action<string> onDismissPhone,
        Action<string, string, Action<bool>> onSendReply)
    {
        this.baseUrl = baseUrl;
        this.onOpenInApp = onOpenInApp;
        this.onDismissPhone = onDismissPhone;
        this.onSendReply = onSendReply;

        WindowStyle = WindowStyle.None;
        AllowsTransparency = true;
        Background = Brushes.Transparent;
        Topmost = true;
        ShowInTaskbar = false;
        ShowActivated = false;
        ResizeMode = ResizeMode.NoResize;
        SizeToContent = SizeToContent.Height;
        Width = WindowCanvasWidth;
        SnapsToDevicePixels = true;
        UseLayoutRounding = true;

        SourceInitialized += (s, e) =>
        {
            var hwnd = new WindowInteropHelper(this).Handle;
            long ex = GetWindowExStyle(hwnd);
            SetWindowExStyle(hwnd, ex | WS_EX_TOOLWINDOW | WS_EX_NOACTIVATE);
        };

        Closing += (s, e) =>
        {
            if (!AllowRealClose)
            {
                e.Cancel = true;
                CollapseAndHide();
            }
        };

        // CRITICAL for WinForms-hosted WPF Window: enables full Arabic/English keyboard input in TextBox!
        try { ElementHost.EnableModelessKeyboardInterop(this); } catch { }

        // Clicking anywhere outside the expanded card immediately closes it smoothly!
        Deactivated += (s, e) =>
        {
            if (isExpanded && IsVisible && !ignoreDeactivateUntilReady)
            {
                CollapseAndHide();
            }
        };

        BuildFalconNotchUi();

        autoCloseTimer = new DispatcherTimer { Interval = TimeSpan.FromMilliseconds(5500) };
        autoCloseTimer.Tick += (s, e) =>
        {
            if (!isHovering && !isTyping)
            {
                autoCloseTimer.Stop();
                CollapseAndHide();
            }
        };
    }

    private void BuildFalconNotchUi()
    {
        var rootCanvas = new Grid
        {
            Background = null,
            Margin = new Thickness(24, 10, 24, 28) // generous shadow cushion — zero click-stealing!
        };

        shellTranslate = new TranslateTransform(0, -48);
        shellScale = new ScaleTransform(0.86, 0.86);
        var tg = new TransformGroup();
        tg.Children.Add(shellScale);
        tg.Children.Add(shellTranslate);

        // Main FalconNotch Liquid Glass Shell (true hardware-antialiased rounded pill/card!)
        shellBorder = new Border
        {
            Width = CompactW,
            HorizontalAlignment = HorizontalAlignment.Center,
            VerticalAlignment = VerticalAlignment.Top,
            CornerRadius = new CornerRadius(20),
            BorderThickness = new Thickness(1.15),
            ClipToBounds = false,
            RenderTransformOrigin = new Point(0.5, 0.0),
            RenderTransform = tg,
            Effect = new DropShadowEffect
            {
                Color = Colors.Black,
                BlurRadius = 28,
                ShadowDepth = 10,
                Direction = 270,
                Opacity = 0.68
            }
        };

        ApplyLiquidGlassBrushes(currentAccent);

        // Inner clipped visual container so dome sheen & bounce light clip perfectly to the exact curved pill!
        var innerClipGrid = new Grid { ClipToBounds = true };

        // Layer 1: FalconNotch Top Dome Specular Sheen (curved glass highlight!)
        topDomeLayer = new Border
        {
            VerticalAlignment = VerticalAlignment.Top,
            Height = 46,
            CornerRadius = new CornerRadius(20, 20, 0, 0),
            IsHitTestVisible = false,
            Background = new LinearGradientBrush
            {
                StartPoint = new Point(0.5, 0),
                EndPoint = new Point(0.5, 1),
                GradientStops = new GradientStopCollection
                {
                    new GradientStop(Color.FromArgb(46, 255, 255, 255), 0.0),
                    new GradientStop(Color.FromArgb(14, 255, 255, 255), 0.45),
                    new GradientStop(Color.FromArgb(0, 255, 255, 255), 1.0)
                }
            }
        };
        innerClipGrid.Children.Add(topDomeLayer);

        // Layer 2: FalconNotch Bottom Accent Bounce Light
        bottomBounceLayer = new Border
        {
            VerticalAlignment = VerticalAlignment.Bottom,
            Height = 32,
            CornerRadius = new CornerRadius(0, 0, 20, 20),
            IsHitTestVisible = false
        };
        UpdateBottomBounce(currentAccent);
        innerClipGrid.Children.Add(bottomBounceLayer);

        // Layer 3: Compact Dynamic Island Pill Content
        compactPanel = BuildCompactPillContent();
        innerClipGrid.Children.Add(compactPanel);

        // Layer 4: Expanded FalconNotch Liquid Glass Card Content
        expandedPanel = BuildExpandedCardContent();
        expandedPanel.Visibility = Visibility.Collapsed;
        innerClipGrid.Children.Add(expandedPanel);

        shellBorder.Child = innerClipGrid;
        rootCanvas.Children.Add(shellBorder);
        Content = rootCanvas;

        // Hover & Swipe-Right to Dismiss
        shellBorder.MouseEnter += (s, e) => isHovering = true;
        shellBorder.MouseLeave += (s, e) => isHovering = false;
        shellBorder.PreviewMouseLeftButtonDown += OnShellMouseDown;
        shellBorder.PreviewMouseMove += OnShellMouseMove;
        shellBorder.PreviewMouseLeftButtonUp += OnShellMouseUp;
        shellBorder.LostMouseCapture += (s, e) =>
        {
            if (isDragging)
            {
                isDragging = false;
                didSwipe = false;
                var snap = new DoubleAnimation(0, TimeSpan.FromMilliseconds(160)) { EasingFunction = new CubicEase { EasingMode = EasingMode.EaseOut } };
                shellTranslate.BeginAnimation(TranslateTransform.XProperty, snap);
                shellBorder.Opacity = 1;
            }
        };
    }

    private Grid BuildCompactPillContent()
    {
        var g = new Grid
        {
            Height = 40,
            Margin = new Thickness(9, 0, 12, 0),
            Cursor = Cursors.Hand
        };
        g.ColumnDefinitions.Add(new ColumnDefinition { Width = GridLength.Auto });
        g.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(1, GridUnitType.Star) });
        g.ColumnDefinitions.Add(new ColumnDefinition { Width = GridLength.Auto });

        var icoBorder = new Border
        {
            Width = 24,
            Height = 24,
            CornerRadius = new CornerRadius(12),
            ClipToBounds = true,
            Background = new SolidColorBrush(Color.FromArgb(30, 255, 255, 255)),
            VerticalAlignment = VerticalAlignment.Center
        };
        compactIconImg = new Image { Stretch = Stretch.UniformToFill };
        RenderOptions.SetBitmapScalingMode(compactIconImg, BitmapScalingMode.HighQuality);
        icoBorder.Child = compactIconImg;
        Grid.SetColumn(icoBorder, 0);
        g.Children.Add(icoBorder);

        var textStack = new StackPanel
        {
            Orientation = Orientation.Horizontal,
            VerticalAlignment = VerticalAlignment.Center,
            Margin = new Thickness(9, 0, 8, 0)
        };
        compactTitleTxt = new TextBlock
        {
            Foreground = Brushes.White,
            FontFamily = new FontFamily("Segoe UI Semibold, Segoe UI"),
            FontSize = 12,
            FontWeight = FontWeights.Bold,
            TextTrimming = TextTrimming.CharacterEllipsis,
            MaxWidth = 115,
            VerticalAlignment = VerticalAlignment.Center
        };
        compactPreviewTxt = new TextBlock
        {
            Foreground = new SolidColorBrush(Color.FromArgb(175, 228, 228, 231)),
            FontFamily = new FontFamily("Segoe UI"),
            FontSize = 11.2,
            Margin = new Thickness(6, 0, 0, 0),
            TextTrimming = TextTrimming.CharacterEllipsis,
            MaxWidth = 65,
            VerticalAlignment = VerticalAlignment.Center
        };
        textStack.Children.Add(compactTitleTxt);
        textStack.Children.Add(compactPreviewTxt);
        Grid.SetColumn(textStack, 1);
        g.Children.Add(textStack);

        compactDot = new Ellipse
        {
            Width = 8,
            Height = 8,
            Fill = new SolidColorBrush(Color.FromRgb(34, 197, 94)),
            VerticalAlignment = VerticalAlignment.Center
        };
        Grid.SetColumn(compactDot, 2);
        g.Children.Add(compactDot);

        g.MouseLeftButtonUp += (s, e) =>
        {
            if (!didSwipe && !isExpanded) MorphToExpanded();
        };
        return g;
    }

    private StackPanel BuildExpandedCardContent()
    {
        var stack = new StackPanel
        {
            Margin = new Thickness(16, 10, 16, 15)
        };

        // Top Notch Grip Pill (click to toggle compact pill)
        var grip = new Border
        {
            Width = 38,
            Height = 4,
            CornerRadius = new CornerRadius(2),
            Background = new SolidColorBrush(Color.FromArgb(56, 255, 255, 255)),
            HorizontalAlignment = HorizontalAlignment.Center,
            Margin = new Thickness(0, 0, 0, 10),
            Cursor = Cursors.Hand
        };
        grip.MouseLeftButtonUp += (s, e) =>
        {
            if (!didSwipe) CollapseAndHide();
        };
        stack.Children.Add(grip);

        // Header Row: Squircle App Icon + App/Sender + Time (ultra-clean, no X button!)
        var header = new Grid();
        header.ColumnDefinitions.Add(new ColumnDefinition { Width = GridLength.Auto });
        header.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(1, GridUnitType.Star) });

        var expIcoWrap = new Border
        {
            Width = 42,
            Height = 42,
            CornerRadius = new CornerRadius(13),
            ClipToBounds = true,
            Background = new SolidColorBrush(Color.FromArgb(24, 255, 255, 255)),
            BorderBrush = new SolidColorBrush(Color.FromArgb(36, 255, 255, 255)),
            BorderThickness = new Thickness(1),
            Cursor = Cursors.Hand,
            VerticalAlignment = VerticalAlignment.Top
        };
        expIconImg = new Image { Stretch = Stretch.UniformToFill };
        RenderOptions.SetBitmapScalingMode(expIconImg, BitmapScalingMode.HighQuality);
        expIcoWrap.Child = expIconImg;
        expIcoWrap.MouseLeftButtonUp += (s, e) =>
        {
            if (didSwipe) return;
            string k = NotifKey;
            CollapseAndHide();
            if (onOpenInApp != null) onOpenInApp(k);
        };
        Grid.SetColumn(expIcoWrap, 0);
        header.Children.Add(expIcoWrap);

        var titleCol = new StackPanel
        {
            Margin = new Thickness(12, 0, 2, 0),
            VerticalAlignment = VerticalAlignment.Center,
            Cursor = Cursors.Hand
        };
        var appTimeRow = new DockPanel { LastChildFill = true };
        expTimeTxt = new TextBlock
        {
            Foreground = new SolidColorBrush(Color.FromArgb(135, 228, 228, 231)),
            FontFamily = new FontFamily("Segoe UI"),
            FontSize = 10.5,
            FontWeight = FontWeights.SemiBold,
            Margin = new Thickness(8, 0, 0, 0)
        };
        DockPanel.SetDock(expTimeTxt, Dock.Right);
        appTimeRow.Children.Add(expTimeTxt);

        expAppTxt = new TextBlock
        {
            Foreground = new SolidColorBrush(Color.FromArgb(175, 228, 228, 231)),
            FontFamily = new FontFamily("Segoe UI Semibold, Segoe UI"),
            FontSize = 11,
            FontWeight = FontWeights.Bold,
            TextTrimming = TextTrimming.CharacterEllipsis
        };
        appTimeRow.Children.Add(expAppTxt);
        titleCol.Children.Add(appTimeRow);

        expTitleTxt = new TextBlock
        {
            Foreground = Brushes.White,
            FontFamily = new FontFamily("Segoe UI"),
            FontSize = 14,
            FontWeight = FontWeights.Bold,
            Margin = new Thickness(0, 2, 0, 0),
            TextTrimming = TextTrimming.CharacterEllipsis
        };
        titleCol.Children.Add(expTitleTxt);
        titleCol.MouseLeftButtonUp += (s, e) =>
        {
            if (!didSwipe) ToggleFullMessage();
        };
        Grid.SetColumn(titleCol, 1);
        header.Children.Add(titleCol);

        stack.Children.Add(header);

        // Message Body (click to toggle full expansion)
        expMsgScroll = new ScrollViewer
        {
            Margin = new Thickness(54, 4, 4, 0),
            MaxHeight = 52,
            VerticalScrollBarVisibility = ScrollBarVisibility.Auto,
            HorizontalScrollBarVisibility = ScrollBarVisibility.Disabled,
            Cursor = Cursors.Hand
        };
        expMsgTxt = new TextBlock
        {
            Foreground = new SolidColorBrush(Color.FromArgb(232, 244, 244, 245)),
            FontFamily = new FontFamily("Segoe UI"),
            FontSize = 12.8,
            LineHeight = 19,
            TextWrapping = TextWrapping.Wrap
        };
        expMsgScroll.Content = expMsgTxt;
        expMsgScroll.MouseLeftButtonUp += (s, e) =>
        {
            if (!didSwipe) ToggleFullMessage();
        };
        stack.Children.Add(expMsgScroll);

        // FalconNotch-style 1-Click OTP Copy Pill
        otpChip = new Border
        {
            Visibility = Visibility.Collapsed,
            Margin = new Thickness(54, 8, 0, 0),
            Padding = new Thickness(11, 5, 11, 5),
            CornerRadius = new CornerRadius(99),
            HorizontalAlignment = HorizontalAlignment.Left,
            Background = new SolidColorBrush(Color.FromArgb(36, 34, 197, 94)),
            BorderBrush = new SolidColorBrush(Color.FromArgb(115, 34, 197, 94)),
            BorderThickness = new Thickness(0.9),
            Cursor = Cursors.Hand
        };
        otpChipTxt = new TextBlock
        {
            Foreground = new SolidColorBrush(Color.FromRgb(134, 239, 172)),
            FontFamily = new FontFamily("Consolas, Segoe UI"),
            FontSize = 11.5,
            FontWeight = FontWeights.Bold
        };
        otpChip.Child = otpChipTxt;
        otpChip.MouseLeftButtonUp += (s, e) =>
        {
            e.Handled = true;
            if (!string.IsNullOrEmpty(currentOtp))
            {
                try
                {
                    Clipboard.SetText(currentOtp);
                    otpChipTxt.Text = "✓ Copied: " + currentOtp;
                }
                catch
                {
                    otpChipTxt.Text = "Clipboard busy — tap again";
                }
            }
        };
        stack.Children.Add(otpChip);

        // FalconNotch Signature Liquid-Glass Quick Reply Pill
        replyContainer = new Border
        {
            Visibility = Visibility.Collapsed,
            Margin = new Thickness(0, 12, 0, 0),
            Padding = new Thickness(13, 5, 6, 5),
            CornerRadius = new CornerRadius(20),
            Background = new SolidColorBrush(Color.FromArgb(92, 6, 8, 13)),
            BorderBrush = new SolidColorBrush(Color.FromArgb(52, 255, 255, 255)),
            BorderThickness = new Thickness(1)
        };

        var replyGrid = new Grid();
        replyGrid.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(1, GridUnitType.Star) });
        replyGrid.ColumnDefinitions.Add(new ColumnDefinition { Width = GridLength.Auto });

        var inputHost = new Grid { VerticalAlignment = VerticalAlignment.Center };
        replyInput = new TextBox
        {
            Background = Brushes.Transparent,
            BorderThickness = new Thickness(0),
            Foreground = Brushes.White,
            CaretBrush = Brushes.White,
            FontFamily = new FontFamily("Segoe UI"),
            FontSize = 13,
            VerticalAlignment = VerticalAlignment.Center,
            VerticalContentAlignment = VerticalAlignment.Center,
            MinHeight = 26,
            AcceptsReturn = false
        };
        replyInput.PreviewMouseLeftButtonDown += (s, e) =>
        {
            FocusReplyBox();
        };
        replyInput.GotFocus += (s, e) => { isTyping = true; autoCloseTimer.Stop(); };
        replyInput.LostFocus += (s, e) =>
        {
            isTyping = false;
            if (isExpanded && !isMsgFullExpanded)
            {
                autoCloseTimer.Stop();
                autoCloseTimer.Interval = TimeSpan.FromMilliseconds(7500);
                autoCloseTimer.Start();
            }
        };
        replyInput.KeyDown += (s, e) =>
        {
            if (e.Key == Key.Enter)
            {
                e.Handled = true;
                SubmitReply();
            }
            else if (e.Key == Key.Escape)
            {
                e.Handled = true;
                CollapseAndHide();
            }
        };
        replyContainer.MouseLeftButtonDown += (s, e) =>
        {
            if (e.OriginalSource != sendBtnBorder && e.OriginalSource != sendBtnIcon)
            {
                FocusReplyBox();
            }
        };
        inputHost.Children.Add(replyInput);
        Grid.SetColumn(inputHost, 0);
        replyGrid.Children.Add(inputHost);

        sendBtnBorder = new Border
        {
            Width = 32,
            Height = 32,
            CornerRadius = new CornerRadius(16),
            Margin = new Thickness(8, 0, 0, 0),
            Background = Brushes.White,
            Cursor = Cursors.Hand,
            VerticalAlignment = VerticalAlignment.Center
        };
        sendBtnIcon = new TextBlock
        {
            Text = "↑",
            Foreground = new SolidColorBrush(Color.FromRgb(9, 9, 11)),
            FontFamily = new FontFamily("Segoe UI"),
            FontSize = 15,
            FontWeight = FontWeights.Bold,
            HorizontalAlignment = HorizontalAlignment.Center,
            VerticalAlignment = VerticalAlignment.Center,
            Margin = new Thickness(0, -1, 0, 0)
        };
        sendBtnBorder.Child = sendBtnIcon;
        sendBtnBorder.MouseLeftButtonUp += (s, e) =>
        {
            e.Handled = true;
            SubmitReply();
        };
        Grid.SetColumn(sendBtnBorder, 1);
        replyGrid.Children.Add(sendBtnBorder);

        replyContainer.Child = replyGrid;
        stack.Children.Add(replyContainer);

        return stack;
    }

    private static Color AccentForPackage(string pkg)
    {
        string low = (pkg ?? "").ToLowerInvariant();
        if (low.Contains("whatsapp")) return Color.FromRgb(34, 197, 94);
        if (low.Contains("instagram")) return Color.FromRgb(236, 72, 153);
        if (low.Contains("youtube")) return Color.FromRgb(239, 68, 68);
        if (low.Contains("snapchat")) return Color.FromRgb(250, 204, 21);
        return Color.FromRgb(228, 228, 231); // Pure Apple Monochrome Platinum (Zero Blue!)
    }

    private void ApplyLiquidGlassBrushes(Color accent)
    {
        // FalconNotch Obsidian Liquid Glass body gradient
        shellBorder.Background = new LinearGradientBrush
        {
            StartPoint = new Point(0.5, 0),
            EndPoint = new Point(0.5, 1),
            GradientStops = new GradientStopCollection
            {
                new GradientStop(Color.FromArgb(236, 17, 19, 25), 0.0),
                new GradientStop(Color.FromArgb(244, 10, 11, 15), 0.52),
                new GradientStop(Color.FromArgb(248, 12, 13, 18), 1.0)
            }
        };
        // Luminous specular top rim -> subtle accent bottom rim
        shellBorder.BorderBrush = new LinearGradientBrush
        {
            StartPoint = new Point(0.5, 0),
            EndPoint = new Point(0.5, 1),
            GradientStops = new GradientStopCollection
            {
                new GradientStop(Color.FromArgb(95, 255, 255, 255), 0.0),
                new GradientStop(Color.FromArgb(28, 255, 255, 255), 0.48),
                new GradientStop(Color.FromArgb(92, accent.R, accent.G, accent.B), 1.0)
            }
        };
    }

    private void UpdateBottomBounce(Color accent)
    {
        if (bottomBounceLayer == null) return;
        bottomBounceLayer.Background = new LinearGradientBrush
        {
            StartPoint = new Point(0.5, 1),
            EndPoint = new Point(0.5, 0),
            GradientStops = new GradientStopCollection
            {
                new GradientStop(Color.FromArgb(34, accent.R, accent.G, accent.B), 0.0),
                new GradientStop(Color.FromArgb(0, accent.R, accent.G, accent.B), 1.0)
            }
        };
    }

    private static string ExtractOtp(string text)
    {
        if (string.IsNullOrEmpty(text)) return null;
        if (!Regex.IsMatch(text, @"\b(otp|passcode|pin|verify|verification|security\s*code|verification\s*code|one[-\s]?time)\b|(رمز|كود\s*(التحقق|التأكيد|الدخول)|التحقق)", RegexOptions.IgnoreCase))
            return null;
        var m = Regex.Match(text, @"(?:^|[\s:\-])(\d{4,8})(?:$|[\s.,!])");
        return m.Success ? m.Groups[1].Value : null;
    }

    public void ShowNotification(string key, string pkg, string appName, string title, string text, string fullText, bool canReply)
    {
        NotifKey = key ?? "";
        isHovering = false;
        isTyping = false;
        isMsgFullExpanded = false;
        currentAccent = AccentForPackage(pkg);
        ApplyLiquidGlassBrushes(currentAccent);
        UpdateBottomBounce(currentAccent);

        string cleanApp = string.IsNullOrWhiteSpace(appName) ? "TalqaPhone" : appName.Trim();
        string cleanTitle = (title ?? "").Trim();
        string cleanMsg = (!string.IsNullOrWhiteSpace(fullText) ? fullText : (text ?? "")).Trim();
        cleanMsg = Regex.Replace(cleanMsg, @"\n{3,}", "\n\n");
        currentFullText = cleanMsg;

        compactTitleTxt.Text = string.IsNullOrEmpty(cleanTitle) ? cleanApp : cleanTitle;
        string oneLine = cleanMsg.Replace("\r", " ").Replace("\n", " · ");
        compactPreviewTxt.Text = oneLine;
        compactDot.Fill = new SolidColorBrush(currentAccent);

        expAppTxt.Text = cleanApp;
        expTimeTxt.Text = DateTime.Now.ToString("h:mm tt");
        expTitleTxt.Text = cleanTitle;
        expMsgTxt.Text = cleanMsg;
        bool isAr = Regex.IsMatch(cleanMsg, @"[\u0600-\u06FF]");
        bool isTitleAr = Regex.IsMatch(cleanTitle, @"[\u0600-\u06FF]");
        compactTitleTxt.FlowDirection = isTitleAr ? FlowDirection.RightToLeft : FlowDirection.LeftToRight;
        expTitleTxt.FlowDirection = isTitleAr ? FlowDirection.RightToLeft : FlowDirection.LeftToRight;
        expMsgTxt.FlowDirection = isAr ? FlowDirection.RightToLeft : FlowDirection.LeftToRight;
        expMsgTxt.TextAlignment = isAr ? TextAlignment.Right : TextAlignment.Left;
        expMsgScroll.MaxHeight = 52;
        expMsgScroll.ScrollToTop();

        currentOtp = ExtractOtp(cleanMsg);
        if (!string.IsNullOrEmpty(currentOtp))
        {
            otpChipTxt.Text = "Copy Code: " + currentOtp;
            otpChip.Visibility = Visibility.Visible;
        }
        else
        {
            otpChip.Visibility = Visibility.Collapsed;
        }

        replyContainer.Visibility = canReply ? Visibility.Visible : Visibility.Collapsed;
        replyContainer.BorderBrush = new SolidColorBrush(Color.FromArgb(88, currentAccent.R, currentAccent.G, currentAccent.B));
        replyInput.Text = "";
        replyInput.IsEnabled = true;
        sendBtnBorder.Background = Brushes.White;
        sendBtnIcon.Text = "↑";
        sendBtnIcon.Foreground = new SolidColorBrush(Color.FromRgb(9, 9, 11));

        hideAnimGen++;
        if (settleTimer != null) { settleTimer.Stop(); settleTimer = null; }
        if (replyCloseTimer != null) { replyCloseTimer.Stop(); replyCloseTimer = null; }

        LoadAppIconAsync(pkg ?? "", key ?? "");
        PositionTopCenter();

        // Keep WS_EX_NOACTIVATE while compact pill so incoming alerts NEVER steal focus!
        SetNoActivateStyle(true);

        // Show as Compact Dynamic Island Pill ONLY — opens into full card ONLY when clicked!
        isExpanded = false;
        compactPanel.Visibility = Visibility.Visible;
        expandedPanel.Visibility = Visibility.Collapsed;
        shellBorder.BeginAnimation(WidthProperty, null);
        shellBorder.BeginAnimation(OpacityProperty, null);
        shellTranslate.BeginAnimation(TranslateTransform.XProperty, null);
        shellTranslate.BeginAnimation(TranslateTransform.YProperty, null);
        shellBorder.Width = CompactW;
        shellBorder.CornerRadius = new CornerRadius(20);
        topDomeLayer.CornerRadius = new CornerRadius(20, 20, 0, 0);
        bottomBounceLayer.CornerRadius = new CornerRadius(0, 0, 20, 20);
        shellBorder.Opacity = 1;
        shellTranslate.X = 0;

        if (!IsVisible) Show();

        // Liquid Drop-In from top edge (Apple Dynamic Island spring!)
        var easeOut = new CubicEase { EasingMode = EasingMode.EaseOut };
        var springY = new DoubleAnimation(-44, 0, TimeSpan.FromMilliseconds(250)) { EasingFunction = easeOut };
        var springSx = new DoubleAnimation(0.84, 1.0, TimeSpan.FromMilliseconds(250)) { EasingFunction = easeOut };
        var springSy = new DoubleAnimation(0.84, 1.0, TimeSpan.FromMilliseconds(250)) { EasingFunction = easeOut };
        shellTranslate.BeginAnimation(TranslateTransform.YProperty, springY);
        shellScale.BeginAnimation(ScaleTransform.ScaleXProperty, springSx);
        shellScale.BeginAnimation(ScaleTransform.ScaleYProperty, springSy);

        // Auto-hide compact pill smoothly after 5.5s if user doesn't click it!
        autoCloseTimer.Stop();
        autoCloseTimer.Interval = TimeSpan.FromMilliseconds(5500);
        autoCloseTimer.Start();
    }

    private void SetNoActivateStyle(bool noActivate)
    {
        try
        {
            var hwnd = new WindowInteropHelper(this).Handle;
            if (hwnd == IntPtr.Zero) return;
            long ex = GetWindowExStyle(hwnd);
            if (noActivate) SetWindowExStyle(hwnd, ex | WS_EX_TOOLWINDOW | WS_EX_NOACTIVATE);
            else SetWindowExStyle(hwnd, (ex | WS_EX_TOOLWINDOW) & ~WS_EX_NOACTIVATE);
        }
        catch { }
    }

    private void FocusReplyBox()
    {
        if (replyInput == null || !replyInput.IsEnabled) return;
        autoCloseTimer.Stop();
        SetNoActivateStyle(false);
        try
        {
            var hwnd = new WindowInteropHelper(this).Handle;
            if (hwnd != IntPtr.Zero) SetForegroundWindow(hwnd);
            Activate();
            replyInput.Focus();
            Keyboard.Focus(replyInput);
        }
        catch { }
    }

    private void MorphToExpanded()
    {
        isExpanded = true;
        ignoreDeactivateUntilReady = true;
        compactPanel.Visibility = Visibility.Collapsed;
        expandedPanel.Visibility = Visibility.Visible;
        expandedPanel.Opacity = 0;

        // Enable real focus + keyboard typing + click-outside-to-close (Deactivated)!
        SetNoActivateStyle(false);
        try
        {
            var hwnd = new WindowInteropHelper(this).Handle;
            if (hwnd != IntPtr.Zero) SetForegroundWindow(hwnd);
            Activate();
        }
        catch { }

        var morphEase = new BackEase { EasingMode = EasingMode.EaseOut, Amplitude = 0.20 };
        var wAnim = new DoubleAnimation(CompactW, ExpandedW, TimeSpan.FromMilliseconds(300)) { EasingFunction = morphEase };
        shellBorder.BeginAnimation(WidthProperty, wAnim);
        shellBorder.CornerRadius = new CornerRadius(28);
        topDomeLayer.CornerRadius = new CornerRadius(28, 28, 0, 0);
        bottomBounceLayer.CornerRadius = new CornerRadius(0, 0, 28, 28);

        var fade = new DoubleAnimation(0, 1, TimeSpan.FromMilliseconds(200))
        {
            BeginTime = TimeSpan.FromMilliseconds(55),
            EasingFunction = new QuadraticEase { EasingMode = EasingMode.EaseOut }
        };
        expandedPanel.BeginAnimation(OpacityProperty, fade);

        // Allow Deactivated (click outside) right after activation settles, and focus reply input if available
        if (settleTimer != null) settleTimer.Stop();
        settleTimer = new DispatcherTimer { Interval = TimeSpan.FromMilliseconds(180) };
        settleTimer.Tick += (s, e) =>
        {
            if (settleTimer != null) settleTimer.Stop();
            ignoreDeactivateUntilReady = false;
            if (isExpanded && replyContainer.Visibility == Visibility.Visible) FocusReplyBox();
        };
        settleTimer.Start();

        autoCloseTimer.Stop();
        autoCloseTimer.Interval = TimeSpan.FromMilliseconds(9500);
        autoCloseTimer.Start();
    }

    private void ToggleFullMessage()
    {
        isMsgFullExpanded = !isMsgFullExpanded;
        expMsgScroll.MaxHeight = isMsgFullExpanded ? 210 : 52;
        if (isMsgFullExpanded)
        {
            autoCloseTimer.Stop();
        }
        else if (isExpanded && !isTyping)
        {
            autoCloseTimer.Stop();
            autoCloseTimer.Interval = TimeSpan.FromMilliseconds(7500);
            autoCloseTimer.Start();
        }
    }

    private void SubmitReply()
    {
        string txt = (replyInput.Text ?? "").Trim();
        if (string.IsNullOrEmpty(txt)) return;
        replyInput.IsEnabled = false;
        sendBtnIcon.Text = "…";
        string k = NotifKey;
        if (onSendReply != null)
        {
            onSendReply(k, txt, ok =>
            {
                Dispatcher.BeginInvoke((Action)(() =>
                {
                    if (NotifKey != k) return;
                    if (ok)
                    {
                        sendBtnBorder.Background = new SolidColorBrush(Color.FromRgb(34, 197, 94));
                        sendBtnIcon.Text = "✓";
                        sendBtnIcon.Foreground = new SolidColorBrush(Color.FromRgb(5, 46, 22));
                        if (replyCloseTimer != null) replyCloseTimer.Stop();
                        replyCloseTimer = new DispatcherTimer { Interval = TimeSpan.FromMilliseconds(260) };
                        replyCloseTimer.Tick += (s2, e2) => { if (replyCloseTimer != null) replyCloseTimer.Stop(); CollapseAndHide(); };
                        replyCloseTimer.Start();
                    }
                    else
                    {
                        replyInput.IsEnabled = true;
                        sendBtnIcon.Text = "↑";
                    }
                }));
            });
        }
    }

    private void DismissNow()
    {
        string k = NotifKey;
        CollapseAndHide();
        if (onDismissPhone != null && !string.IsNullOrEmpty(k)) onDismissPhone(k);
    }

    private int hideAnimGen = 0;
    private DispatcherTimer settleTimer;
    private DispatcherTimer replyCloseTimer;

    public void CollapseAndHide()
    {
        autoCloseTimer.Stop();
        if (settleTimer != null) { settleTimer.Stop(); settleTimer = null; }
        if (replyCloseTimer != null) { replyCloseTimer.Stop(); replyCloseTimer = null; }
        isExpanded = false;
        isTyping = false;
        SetNoActivateStyle(true);
        if (!IsVisible) return;

        int gen = ++hideAnimGen;
        var easeIn = new CubicEase { EasingMode = EasingMode.EaseIn };
        var wBack = new DoubleAnimation(CompactW * 0.72, TimeSpan.FromMilliseconds(180)) { EasingFunction = easeIn };
        var yBack = new DoubleAnimation(-42, TimeSpan.FromMilliseconds(190)) { EasingFunction = easeIn };
        var opBack = new DoubleAnimation(0, TimeSpan.FromMilliseconds(175)) { EasingFunction = easeIn };
        opBack.Completed += (s, e) =>
        {
            if (gen != hideAnimGen) return;
            Hide();
            shellBorder.BeginAnimation(OpacityProperty, null);
            shellBorder.BeginAnimation(WidthProperty, null);
            shellTranslate.BeginAnimation(TranslateTransform.YProperty, null);
            shellTranslate.BeginAnimation(TranslateTransform.XProperty, null);
            shellBorder.Opacity = 1;
            shellTranslate.X = 0;
            shellTranslate.Y = 0;
        };
        shellBorder.BeginAnimation(WidthProperty, wBack);
        shellTranslate.BeginAnimation(TranslateTransform.YProperty, yBack);
        shellBorder.BeginAnimation(OpacityProperty, opBack);
    }

    private void OnShellMouseDown(object sender, MouseButtonEventArgs e)
    {
        if (e.OriginalSource is TextBox || IsInsideTextBox(e.OriginalSource as DependencyObject)) return;
        isDragging = true;
        didSwipe = false;
        dragStartScreen = PointToScreen(e.GetPosition(this));
    }

    private void OnShellMouseMove(object sender, MouseEventArgs e)
    {
        if (!isDragging || e.LeftButton != MouseButtonState.Pressed) return;
        Point cur = PointToScreen(e.GetPosition(this));
        double dpiX = 1.0;
        try
        {
            var src = PresentationSource.FromVisual(this);
            if (src != null && src.CompositionTarget != null && src.CompositionTarget.TransformToDevice.M11 > 0)
                dpiX = src.CompositionTarget.TransformToDevice.M11;
        }
        catch { }
        double dx = (cur.X - dragStartScreen.X) / dpiX;
        if (dx > 10)
        {
            if (!didSwipe)
            {
                didSwipe = true;
                try { shellBorder.CaptureMouse(); } catch { }
            }
            shellTranslate.BeginAnimation(TranslateTransform.XProperty, null);
            shellTranslate.X = dx;
            shellBorder.Opacity = Math.Max(0.22, 1.0 - (dx / 250.0));
        }
        else if (didSwipe)
        {
            shellTranslate.BeginAnimation(TranslateTransform.XProperty, null);
            shellTranslate.X = 0;
            shellBorder.Opacity = 1;
        }
    }

    private void OnShellMouseUp(object sender, MouseButtonEventArgs e)
    {
        if (!isDragging) return;
        isDragging = false;
        try { if (shellBorder.IsMouseCaptured) shellBorder.ReleaseMouseCapture(); } catch { }
        if (didSwipe)
        {
            if (shellTranslate.X >= 90)
            {
                string k = NotifKey;
                autoCloseTimer.Stop();
                if (settleTimer != null) { settleTimer.Stop(); settleTimer = null; }
                if (replyCloseTimer != null) { replyCloseTimer.Stop(); replyCloseTimer = null; }
                isExpanded = false;
                isTyping = false;
                isHovering = false;
                SetNoActivateStyle(true);
                int gen = ++hideAnimGen;
                var fly = new DoubleAnimation(420, TimeSpan.FromMilliseconds(170)) { EasingFunction = new CubicEase { EasingMode = EasingMode.EaseIn } };
                var op = new DoubleAnimation(0, TimeSpan.FromMilliseconds(160));
                op.Completed += (s2, e2) =>
                {
                    if (gen != hideAnimGen) return;
                    Hide();
                    shellTranslate.BeginAnimation(TranslateTransform.XProperty, null);
                    shellBorder.BeginAnimation(OpacityProperty, null);
                    shellTranslate.X = 0;
                    shellBorder.Opacity = 1;
                };
                shellTranslate.BeginAnimation(TranslateTransform.XProperty, fly);
                shellBorder.BeginAnimation(OpacityProperty, op);
                if (onDismissPhone != null && !string.IsNullOrEmpty(k)) onDismissPhone(k);
            }
            else
            {
                var snap = new DoubleAnimation(0, TimeSpan.FromMilliseconds(200)) { EasingFunction = new CubicEase { EasingMode = EasingMode.EaseOut } };
                shellTranslate.BeginAnimation(TranslateTransform.XProperty, snap);
                shellBorder.Opacity = 1;
            }
        }
    }

    private static bool IsInsideTextBox(DependencyObject obj)
    {
        while (obj != null)
        {
            if (obj is TextBox) return true;
            if (obj is System.Windows.Media.Visual || obj is System.Windows.Media.Media3D.Visual3D)
                obj = VisualTreeHelper.GetParent(obj);
            else
                obj = LogicalTreeHelper.GetParent(obj);
        }
        return false;
    }

    private void PositionTopCenter()
    {
        var wa = SystemParameters.WorkArea;
        Left = wa.Left + (wa.Width - Width) / 2.0;
        Top = wa.Top + 2;
    }

    private void LoadAppIconAsync(string pkg, string expectedKey)
    {
        compactIconImg.Source = null;
        expIconImg.Source = null;
        if (string.IsNullOrEmpty(pkg)) return;
        Task.Run(() =>
        {
            try
            {
                var req = (HttpWebRequest)WebRequest.Create(baseUrl + "/api/app-icon?pkg=" + Uri.EscapeDataString(pkg));
                req.Proxy = null;
                req.Timeout = 3000;
                using (var resp = req.GetResponse())
                using (var st = resp.GetResponseStream())
                {
                    if (st == null) return;
                    using (var ms = new MemoryStream())
                    {
                        st.CopyTo(ms);
                        ms.Position = 0;
                        var bmp = new BitmapImage();
                        bmp.BeginInit();
                        bmp.CacheOption = BitmapCacheOption.OnLoad;
                        bmp.StreamSource = ms;
                        bmp.EndInit();
                        bmp.Freeze();
                        Dispatcher.BeginInvoke((Action)(() =>
                        {
                            if (NotifKey != expectedKey) return;
                            compactIconImg.Source = bmp;
                            expIconImg.Source = bmp;
                        }));
                    }
                }
            }
            catch { }
        });
    }
}
