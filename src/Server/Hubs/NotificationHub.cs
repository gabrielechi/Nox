using Microsoft.AspNetCore.Authentication.JwtBearer;
using Microsoft.AspNetCore.Authorization;
using Microsoft.AspNetCore.SignalR;

namespace Server.Hubs
{
    /// <summary>
    /// Real-time signals for the signed-in user (new chat message, new incoming file, prekeys running low).
    /// Clients only listen: the hub has no methods to call and never carries content.
    /// </summary>
    [Authorize(AuthenticationSchemes = JwtBearerDefaults.AuthenticationScheme)]
    public class NotificationHub : Hub
    {
    }
}
