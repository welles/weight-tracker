# syntax=docker/dockerfile:1

FROM mcr.microsoft.com/dotnet/sdk:10.0 AS build
WORKDIR /src
COPY server/*.props server/global.json server/WeightTracker.slnx ./server/
COPY server/WeightTracker.Server/WeightTracker.Server.csproj ./server/WeightTracker.Server/
RUN dotnet restore server/WeightTracker.Server/WeightTracker.Server.csproj
COPY server/WeightTracker.Server/ ./server/WeightTracker.Server/
RUN dotnet publish server/WeightTracker.Server/WeightTracker.Server.csproj -c Release -o /app --no-restore

FROM mcr.microsoft.com/dotnet/aspnet:10.0
WORKDIR /app
ENV ASPNETCORE_HTTP_PORTS=8080 \
    TZ=Europe/Berlin \
    ConnectionStrings__Default="Data Source=/data/weight-tracker.db" \
    WeightTracker__DataProtectionKeysPath=/data/keys \
    DOTNET_CLI_TELEMETRY_OPTOUT=1
RUN mkdir -p /data/keys && chown -R $APP_UID /data
COPY --from=build /app .
# The Android app of the same commit (CI puts it into android-dist/; empty in a local build), see /api/v1/meta.
COPY android-dist/ /app/android/
USER $APP_UID
VOLUME /data
EXPOSE 8080
HEALTHCHECK --interval=30s --timeout=5s --start-period=20s --retries=3 CMD ["dotnet", "WeightTracker.Server.dll", "--healthcheck"]

# Commit the image was built from (shown in the web app and /api/v1/meta). Last, so a new commit only changes this layer.
ARG COMMIT=""
ARG COMMIT_TIME=""
ENV WEIGHTTRACKER_COMMIT=${COMMIT} \
    WEIGHTTRACKER_COMMIT_TIME=${COMMIT_TIME}

ENTRYPOINT ["dotnet", "WeightTracker.Server.dll"]
