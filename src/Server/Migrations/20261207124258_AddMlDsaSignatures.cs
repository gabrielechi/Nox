using Microsoft.EntityFrameworkCore.Migrations;

#nullable disable

namespace Server.Migrations
{
    /// <inheritdoc />
    public partial class AddMlDsaSignatures : Migration
    {
        /// <inheritdoc />
        protected override void Up(MigrationBuilder migrationBuilder)
        {
            migrationBuilder.AddColumn<byte[]>(
                name: "MlDsaSignature",
                table: "SignedPreKeys",
                type: "BLOB",
                nullable: true);

            migrationBuilder.AddColumn<byte[]>(
                name: "MlDsaSignature",
                table: "KemPreKeys",
                type: "BLOB",
                nullable: true);

            migrationBuilder.AddColumn<byte[]>(
                name: "MlDsaPublicKey",
                table: "AspNetUsers",
                type: "BLOB",
                nullable: true);
        }

        /// <inheritdoc />
        protected override void Down(MigrationBuilder migrationBuilder)
        {
            migrationBuilder.DropColumn(
                name: "MlDsaSignature",
                table: "SignedPreKeys");

            migrationBuilder.DropColumn(
                name: "MlDsaSignature",
                table: "KemPreKeys");

            migrationBuilder.DropColumn(
                name: "MlDsaPublicKey",
                table: "AspNetUsers");
        }
    }
}
