# The Python loaders and a subset of the data, loaded into the voters database by the voters-loader Job on the kind
# cluster, see deploy/kind/voters-loader.yaml. Built from the repository root by bin/build-images.sh, which creates
# the data subset and passes it as the data build context:
#   docker build -f db/loader.Dockerfile --build-context data=<data subset folder> -t voters-loader .
FROM python:3.12-slim
RUN apt-get update && apt-get install -y --no-install-recommends postgresql-client && rm -rf /var/lib/apt/lists/*
COPY db/requirements.txt /opt/voters/db/requirements.txt
RUN pip install --no-cache-dir -r /opt/voters/db/requirements.txt
COPY bin/load-data.sh bin/kind-load-data.sh bin/upgrade-db.sh bin/load-elections.sh /opt/voters/bin/
# The SQL, so bin/upgrade-db.sh can add tables to a database that's already loaded
COPY db/*.py db/*.sql db/*.txt /opt/voters/db/
COPY --from=data . /data
RUN useradd --uid 10001 --no-create-home --shell /usr/sbin/nologin voters
USER 10001
ENTRYPOINT ["/opt/voters/bin/kind-load-data.sh"]
