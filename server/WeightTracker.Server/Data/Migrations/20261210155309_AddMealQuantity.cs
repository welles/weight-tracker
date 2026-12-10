using Microsoft.EntityFrameworkCore.Migrations;

#nullable disable

namespace WeightTracker.Server.Data.Migrations
{
    /// <inheritdoc />
    public partial class AddMealQuantity : Migration
    {
        /// <inheritdoc />
        protected override void Up(MigrationBuilder migrationBuilder)
        {
            migrationBuilder.AddColumn<int>(
                name: "Quantity",
                table: "Meals",
                type: "INTEGER",
                nullable: false,
                // Dishes entered before there was a quantity are one piece.
                defaultValue: 1);
        }

        /// <inheritdoc />
        protected override void Down(MigrationBuilder migrationBuilder)
        {
            migrationBuilder.DropColumn(
                name: "Quantity",
                table: "Meals");
        }
    }
}
