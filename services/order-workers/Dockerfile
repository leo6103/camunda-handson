# No build step and no dependencies, so a single stage is honest here.
FROM node:22-alpine

ENV NODE_ENV=production
WORKDIR /app

COPY package.json ./
COPY src ./src
COPY bpmn ./bpmn

# The ledger is the business database stand-in: it must survive a container restart, so it lives
# on a volume owned by the unprivileged user the process runs as.
RUN mkdir -p /app/state && chown -R node:node /app
USER node
ENV STATE_PATH=/app/state/ledger.json

EXPOSE 9464
HEALTHCHECK --interval=30s --timeout=5s --start-period=15s --retries=3 \
  CMD node -e "fetch('http://127.0.0.1:'+(process.env.METRICS_PORT||9464)+'/health').then(r=>process.exit(r.ok?0:1)).catch(()=>process.exit(1))"

CMD ["node", "src/main.js"]
