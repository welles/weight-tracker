using Microsoft.EntityFrameworkCore.Migrations;

#nullable disable

namespace WeightTracker.Server.Data.Migrations
{
    /// <inheritdoc />
    public partial class AddMealAmount : Migration
    {
        /// <inheritdoc />
        protected override void Up(MigrationBuilder migrationBuilder)
        {
            migrationBuilder.AddColumn<double>(
                name: "Quantity",
                table: "Meals",
                type: "REAL",
                nullable: false,
                // Dishes entered before there were amounts are one piece.
                defaultValue: 1.0);

            migrationBuilder.AddColumn<string>(
                name: "Unit",
                table: "Meals",
                type: "TEXT",
                maxLength: 20,
                nullable: true);
        }

        /// <inheritdoc />
        protected override void Down(MigrationBuilder migrationBuilder)
        {
            migrationBuilder.DropColumn(
                name: "Quantity",
                table: "Meals");

            migrationBuilder.DropColumn(
                name: "Unit",
                table: "Meals");
        }
    }
}
