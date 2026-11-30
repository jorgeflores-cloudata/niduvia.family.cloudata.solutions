using System.Diagnostics;
using System.Text.Json;

namespace Niduvia.Agent;

internal static class Theme
{
    public static Icon AppIcon()=>Icon.ExtractAssociatedIcon(Environment.ProcessPath!)??SystemIcons.Shield;
    public static readonly Color Primary=ColorTranslator.FromHtml("#3157d5");
    public static readonly Color Ink=ColorTranslator.FromHtml("#172033");
    public static readonly Color Muted=ColorTranslator.FromHtml("#667085");
    public static readonly Color Paper=ColorTranslator.FromHtml("#f6f8fc");
    public static Label Label(string text,int size=10, bool bold=false)=>new(){Text=text,AutoSize=true,ForeColor=Ink,Font=new Font("Segoe UI",size,bold?FontStyle.Bold:FontStyle.Regular),Margin=new Padding(0,5,0,5)};
    public static Button Button(string text)=>new(){Text=text,Height=42,AutoSize=true,BackColor=Primary,ForeColor=Color.White,FlatStyle=FlatStyle.Flat,Font=new Font("Segoe UI",10,FontStyle.Bold),Padding=new Padding(16,0,16,0),Margin=new Padding(0,10,10,0)};
}

internal sealed class ManagementForm:Form
{
    private readonly ComboBox accounts=new(){DropDownStyle=ComboBoxStyle.DropDownList,Width=500};
    private readonly TextBox server=new(){Text="https://family.cloudata.solutions/niduvia",Width=500};
    private readonly TextBox code=new(){Width=260,CharacterCasing=CharacterCasing.Upper,PlaceholderText="Código del panel web",MaxLength=32};
    private readonly CheckBox confirmed=new(){Text="Confirmo que esta es la cuenta Windows de mi hijo o hija.",AutoSize=true,MaximumSize=new Size(500,0)};
    private readonly Label accountWarning=new(){AutoSize=true,MaximumSize=new Size(500,0),ForeColor=Theme.Muted,Visible=false};
    private readonly Label result=Theme.Label("Comprobando el servicio…");
    private readonly Button pair=Theme.Button("Vincular este equipo");
    private readonly Button checkUpdates=Theme.Button("Buscar actualizaciones");
    private readonly Label updateStatus=Theme.Label("");
    private readonly CancellationTokenSource updateCancellation=new();
    private AvailableUpdate? availableUpdate;
    private List<UserAccount> users=[];
    public ManagementForm()
    {
        Text=$"{Program.ProductName} · Configuración familiar";Icon=Theme.AppIcon();Size=new Size(610,690);MinimumSize=new Size(570,630);StartPosition=FormStartPosition.CenterScreen;BackColor=Color.White;Font=new Font("Segoe UI",10);AutoScaleMode=AutoScaleMode.Dpi;
        var content=new FlowLayoutPanel{Dock=DockStyle.Fill,FlowDirection=FlowDirection.TopDown,WrapContents=false,AutoScroll=true,Padding=new Padding(28)};
        Controls.Add(content);
        var brand=Theme.Label(Program.Wordmark,26,true);brand.ForeColor=Theme.Primary;content.Controls.Add(brand);content.Controls.Add(Theme.Label($"de Cloudata · Cuidado digital familiar · versión {Program.Version}"));
        content.Controls.Add(new Label{Height=15});
        content.Controls.Add(Theme.Label("1. Elige la cuenta Windows de tu hijo",13,true));
        content.Controls.Add(new Label{Text="Puedes vincular una cuenta estándar o administradora. Inicia sesión una vez en ella para que aparezca aquí.",MaximumSize=new Size(500,0),AutoSize=true,ForeColor=Theme.Muted});
        content.Controls.Add(accounts);content.Controls.Add(accountWarning);content.Controls.Add(confirmed);
        accounts.SelectedIndexChanged+=(_,_)=>
        {
            confirmed.Checked=false;
            var account=accounts.SelectedItem as UserAccount;
            accountWarning.Text=account?.IsAdministrator==true
                ? "Esta cuenta conserva sus permisos de administrador y puede modificar o desinstalar Faro de Cloudata."
                : "El tipo de esta cuenta no se pudo identificar. Si tiene permisos de administrador, puede modificar o desinstalar Faro de Cloudata.";
            accountWarning.Visible=account!=null&&account.IsAdministrator!=false;
        };
        content.Controls.Add(Theme.Label("2. Obtén el código en el panel familiar",13,true));
        content.Controls.Add(new Label{Text="En el panel, abre el perfil de tu hijo → Añadir dispositivo → Windows. El código es de un solo uso.",MaximumSize=new Size(500,0),AutoSize=true,ForeColor=Theme.Muted});
        var portal=Theme.Button("Abrir panel familiar");portal.Click+=(_,_)=>Process.Start(new ProcessStartInfo("https://family.cloudata.solutions/niduvia"){UseShellExecute=true});content.Controls.Add(portal);
        content.Controls.Add(Theme.Label("Dirección del panel"));content.Controls.Add(server);
        content.Controls.Add(Theme.Label("Código de vinculación"));content.Controls.Add(code);content.Controls.Add(pair);
        content.Controls.Add(new Label{Height=8});result.MaximumSize=new Size(500,0);content.Controls.Add(result);
        var actions=new FlowLayoutPanel{Width=510,Height=62};var refresh=Theme.Button("Actualizar cuentas y estado");refresh.Click+=async(_,_)=>{ReloadAccounts();await RefreshStatus();};var disconnect=Theme.Button("Desvincular");disconnect.BackColor=ColorTranslator.FromHtml("#b42318");disconnect.Click+=async(_,_)=>{if(MessageBox.Show(this,"Se retirarán las reglas de este equipo y sus credenciales locales. ¿Desvincular?",Program.ProductName,MessageBoxButtons.YesNo,MessageBoxIcon.Question)!=DialogResult.Yes)return;try{await PipeClient.Send(new{action="disconnect"});await RefreshStatus();}catch(Exception e){ShowError(e);}};actions.Controls.Add(refresh);actions.Controls.Add(disconnect);content.Controls.Add(actions);
        content.Controls.Add(new Label{Text="Faro de Cloudata es visible y supervisa la cuenta elegida. El filtro web se activa cuando esa es la única cuenta con sesión activa.",MaximumSize=new Size(500,0),AutoSize=true,ForeColor=Theme.Muted,Font=new Font("Segoe UI",9)});
        content.Controls.Add(checkUpdates);updateStatus.MaximumSize=new Size(500,0);content.Controls.Add(updateStatus);
        checkUpdates.Click+=async(_,_)=>await CheckUpdates();
        FormClosed+=(_,_)=>{updateCancellation.Cancel();updateCancellation.Dispose();};
        pair.Click+=async(_,_)=>await Enroll();
        Load+=async(_,_)=>{ReloadAccounts();await RefreshStatus();};
    }
    private async Task CheckUpdates()
    {
        if(availableUpdate!=null)
        {
            try
            {
                Process.Start(new ProcessStartInfo(availableUpdate.DownloadUri.AbsoluteUri){UseShellExecute=true});
                updateStatus.Text="Descarga abierta en el navegador. Ejecuta el instalador para actualizar Faro de Cloudata en este equipo.";
            }
            catch{updateStatus.ForeColor=ColorTranslator.FromHtml("#b42318");updateStatus.Text="No se pudo abrir el navegador. Inténtalo de nuevo.";}
            return;
        }
        checkUpdates.Enabled=false;updateStatus.ForeColor=Theme.Muted;updateStatus.Text="Buscando actualizaciones…";
        try
        {
            availableUpdate=await UpdateChecker.CheckAsync(Program.Version,updateCancellation.Token);
            if(IsDisposed)return;
            if(availableUpdate==null){updateStatus.Text=$"Tienes la versión más reciente disponible ({Program.Version}).";return;}
            checkUpdates.Text=$"Descargar versión {availableUpdate.Version}";
            updateStatus.ForeColor=Theme.Ink;
            updateStatus.Text=$"Hay una actualización disponible{(availableUpdate.IsPrerelease?" de prueba":"")}. Pulsa Descargar para abrir el instalador oficial en tu navegador.";
        }
        catch(OperationCanceledException)when(updateCancellation.IsCancellationRequested){}
        catch{if(!IsDisposed){updateStatus.ForeColor=ColorTranslator.FromHtml("#b42318");updateStatus.Text="No se pudieron consultar las actualizaciones. Revisa tu conexión e inténtalo de nuevo.";}}
        finally{if(!IsDisposed)checkUpdates.Enabled=true;}
    }
    private void ReloadAccounts()
    {
        try
        {
            var selected=(accounts.SelectedItem as UserAccount)?.Sid;users=Native.LocalUsers();accounts.Items.Clear();
            foreach(var user in users)accounts.Items.Add(user);
            accounts.SelectedIndex=selected==null?-1:users.FindIndex(u=>u.Sid==selected);
        }
        catch(Exception error){result.Text="No se pudieron enumerar las cuentas de Windows. "+error.Message;}
    }
    private void ShowError(Exception e){result.ForeColor=ColorTranslator.FromHtml("#b42318");result.Text=e.Message;}
    private async Task RefreshStatus()
    {
        try
        {
            var status=await PipeClient.Send(new{action="status"});
            if(status.GetProperty("enrolled").GetBoolean())
            {
                var name=status.GetProperty("child_name").GetString();var sid=status.GetProperty("child_sid").GetString();
                var index=users.FindIndex(u=>u.Sid==sid);if(index>=0)accounts.SelectedIndex=index;
                result.ForeColor=Theme.Ink;result.Text=$"Equipo vinculado a {name}. Reglas v{status.GetProperty("policy_version").GetInt32()}.\n"+status.GetProperty("last_error").GetString();
            }
            else {result.ForeColor=Theme.Muted;result.Text="Servicio instalado. Completa los pasos para vincular este equipo.";}
        }
        catch{result.ForeColor=ColorTranslator.FromHtml("#b42318");result.Text="El servicio de protección no responde. Instala Faro de Cloudata con el instalador o reinicia su servicio desde Servicios de Windows.";}
    }
    private async Task Enroll()
    {
        if(accounts.SelectedItem is not UserAccount account||!confirmed.Checked){result.Text="Selecciona la cuenta del menor y confirma tu elección.";return;}
        if(string.IsNullOrWhiteSpace(code.Text)){result.Text="Introduce el código temporal de tu panel familiar.";return;}
        pair.Enabled=false;result.Text="Vinculando de forma segura…";
        try
        {
            var url=server.Text.Trim().TrimEnd('/');if(!url.EndsWith("/api",StringComparison.Ordinal))url+="/api";
            await PipeClient.Send(new{action="enroll",api_base=url,code=code.Text.Trim(),child_sid=account.Sid});code.Clear();await RefreshStatus();
        }catch(Exception e){ShowError(e);}finally{pair.Enabled=true;}
    }
}

internal sealed class SessionContext:ApplicationContext
{
    private readonly NotifyIcon tray;
    private readonly System.Windows.Forms.Timer timer=new(){Interval=5000};
    private readonly Form window=new(){Text=$"{Program.ProductName} · Mi tiempo",Size=new Size(440,410),MinimumSize=new Size(400,380),StartPosition=FormStartPosition.CenterScreen,BackColor=Color.White,Icon=Theme.AppIcon(),Font=new Font("Segoe UI",10)};
    private readonly Label headline=Theme.Label("Conectando con mi familia",18,true);
    private readonly Label detail=Theme.Label("Cargando reglas…");
    private readonly TextBox reason=new(){PlaceholderText="¿Para qué necesitas más tiempo?",Width=340,MaxLength=280};
    private readonly Label message=Theme.Label("");
    private readonly Stopwatch elapsed=Stopwatch.StartNew();
    private bool busy;private DateTimeOffset? blockedSince;private DateTimeOffset lastLock;
    private bool? lastLockResult;
    private int connectionFailures;
    private bool requestBusy;
    public SessionContext()
    {
        var menu=new ContextMenuStrip();menu.Items.Add("Mi tiempo",null,(_,_)=>Open());menu.Items.Add("Solicitar 15 minutos",null,async(_,_)=>await Ask());menu.Items.Add("Panel familiar",null,(_,_)=>Process.Start(new ProcessStartInfo("https://family.cloudata.solutions/niduvia"){UseShellExecute=true}));
        tray=new NotifyIcon{Icon=Theme.AppIcon(),Text=$"{Program.ProductName} · Protección familiar",Visible=true,ContextMenuStrip=menu};tray.DoubleClick+=(_,_)=>Open();
        var flow=new FlowLayoutPanel{Dock=DockStyle.Fill,Padding=new Padding(25),FlowDirection=FlowDirection.TopDown,WrapContents=false};window.Controls.Add(flow);
        var brand=Theme.Label($"{Program.Wordmark} · de Cloudata",12,true);brand.ForeColor=Theme.Primary;flow.Controls.Add(brand);flow.Controls.Add(headline);detail.MaximumSize=new Size(340,0);flow.Controls.Add(detail);flow.Controls.Add(new Label{Height=12});flow.Controls.Add(reason);
        var request=Theme.Button("Pedir 15 minutos más");request.Click+=async(_,_)=>await Ask();flow.Controls.Add(request);message.MaximumSize=new Size(340,0);flow.Controls.Add(message);flow.Controls.Add(Theme.Label("Tu familia configura estas reglas desde el panel.",9));
        window.FormClosing+=(_,e)=>{if(e.CloseReason==CloseReason.UserClosing){e.Cancel=true;window.Hide();}};
        timer.Tick+=async(_,_)=>await Sample();timer.Start();_=Sample();
        Application.ApplicationExit+=(_,_)=>{tray.Visible=false;tray.Dispose();};
    }
    private void Open(){window.Show();window.Activate();}
    private async Task Ask()
    {
        if(requestBusy)return;requestBusy=true;
        try{await PipeClient.Send(new{action="request",minutes=15,reason=reason.Text.Trim()});message.Text="Solicitud enviada. Tu familia puede aprobarla desde el panel.";tray.ShowBalloonTip(4000,Program.ProductName,"Solicitud de tiempo enviada.",ToolTipIcon.Info);}
        catch(Exception e){message.Text=e.Message;Open();}
        finally{requestBusy=false;}
    }
    private async Task Sample()
    {
        if(busy)return;busy=true;
        try
        {
            var seconds=Math.Clamp((int)elapsed.Elapsed.TotalSeconds,0,10);elapsed.Restart();
            var current=Native.Foreground();var status=await PipeClient.Send(new{action="sample",app_name=current.App,seconds,idle_seconds=current.IdleSeconds,lock_succeeded=lastLockResult});
            connectionFailures=0;
            if(!status.GetProperty("enrolled").GetBoolean()){headline.Text="Este equipo está sin vincular";detail.Text="Pide a tu familia que abra la configuración de Faro de Cloudata.";return;}
            var remaining=status.GetProperty("remaining_seconds").GetInt32();headline.Text=$"Hola, {status.GetProperty("child_name").GetString()}";
            detail.Text=$"Te quedan {Math.Max(0,remaining/60)} minutos hoy.\n"+status.GetProperty("last_error").GetString();
            if(status.GetProperty("blocked").GetBoolean())
            {
                detail.Text=status.GetProperty("reason").GetString();
                if(blockedSince==null){blockedSince=DateTimeOffset.UtcNow;Open();tray.ShowBalloonTip(10000,Program.ProductName,detail.Text,ToolTipIcon.Info);}
                var foregroundKey=Niduvia.Core.PolicyEngine.AppKey(current.App);
                if(DateTimeOffset.UtcNow-blockedSince>TimeSpan.FromSeconds(15)&&DateTimeOffset.UtcNow-lastLock>TimeSpan.FromSeconds(5)&&foregroundKey is not ("" or "idle" or "lockapp" or "logonui"))
                {lastLockResult=Native.LockWorkStation();lastLock=DateTimeOffset.UtcNow;if(lastLockResult==false)message.Text="Windows no permitió bloquear la sesión. Pide a tu familia que revise el equipo.";}
            }
            else {blockedSince=null;lastLockResult=null;}
        }
        catch{detail.Text="No se pudo contactar con el servicio. Pide a tu familia que revise la instalación.";if(++connectionFailures>=8)ExitThread();}
        finally{busy=false;}
    }
    protected override void Dispose(bool disposing){if(disposing){timer.Dispose();tray.Visible=false;tray.Dispose();window.Dispose();}base.Dispose(disposing);}
}
